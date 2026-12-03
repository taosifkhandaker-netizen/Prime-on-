package com.usbtracker.local

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.os.Build
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private lateinit var database: UsbDatabase
    private lateinit var statusText: TextView
    private lateinit var monitorButton: Button
    private lateinit var autoRecoveryCheckBox: CheckBox
    private lateinit var activeContainer: LinearLayout
    private lateinit var deviceContainer: LinearLayout
    private lateinit var deviceDurationContainer: LinearLayout
    private var deviceDurationStatusView: TextView? = null
    private var deviceTodayDurationView: TextView? = null
    private var deviceMonthDurationView: TextView? = null
    private var deviceLifetimeDurationView: TextView? = null
    private lateinit var chargingContainer: LinearLayout
    private lateinit var historyContainer: LinearLayout
    private lateinit var historyTitle: TextView
    private lateinit var deviceFilterSpinner: Spinner
    private lateinit var infoText: TextView
    private lateinit var todayValue: TextView
    private lateinit var weekValue: TextView
    private lateinit var monthValue: TextView
    private lateinit var lifetimeValue: TextView

    private lateinit var usageDb: UsageAnalyticsDb
    private lateinit var usageCollector: UsageEventCollector
    private lateinit var usagePermissionButton: Button
    private lateinit var usageBackgroundButton: Button
    private lateinit var usageStatusText: TextView
    private lateinit var batteryTrackingStatusText: TextView
    private lateinit var batteryTrackingButton: Button
    private lateinit var accessibilityDetectionStatusText: TextView
    private lateinit var accessibilityDetectionButton: Button
    private lateinit var usageRefreshText: TextView
    private lateinit var usageStatsContainer: LinearLayout
    private lateinit var usageAppsContainer: LinearLayout
    private lateinit var usageRankingRangeLabel: TextView
    private lateinit var appRankingSortButton: Button
    private lateinit var appUsageSection: LinearLayout
    private lateinit var screenHistorySection: LinearLayout
    private lateinit var screenHistoryContainer: LinearLayout
    private lateinit var appUsageSectionTab: TextView
    private lateinit var screenHistorySectionTab: TextView
    private var selectedUsageSection: String = SECTION_APP_USAGE
    private var sortAppsByBattery = false
    private var sortAppsByEnergy = false
    private lateinit var screenSummaryPeriodView: TextView
    private lateinit var screenSummaryTotalView: TextView
    private lateinit var screenSummaryAverageView: TextView
    private lateinit var screenDailyHistoryContainer: LinearLayout
    private val screenDailyValueViews = mutableMapOf<LocalDate, TextView>()
    private val screenMonthValueViews = mutableMapOf<YearMonth, TextView>()
    private val screenYearValueViews = mutableMapOf<Int, TextView>()
    private var expandedScreenYear: Int? = null
    private var expandedScreenMonth: YearMonth? = null
    private var expandedScreenDate: LocalDate? = null
    private lateinit var floatingTimerToggle: CheckBox
    private lateinit var floatingTimerStatusText: TextView
    private lateinit var floatingTimerPermissionButton: Button
    private lateinit var floatingTimerSizeLabel: TextView
    private lateinit var floatingTimerOpacityLabel: TextView
    private lateinit var floatingTimerMode1Row1Spinner: Spinner
    private lateinit var floatingTimerMode1Row2Spinner: Spinner
    private lateinit var floatingTimerMode1Row3Spinner: Spinner
    private lateinit var floatingTimerMode1Row4Spinner: Spinner
    private lateinit var floatingTimerMode2Row1Spinner: Spinner
    private lateinit var floatingTimerMode2Row2Spinner: Spinner
    private lateinit var floatingTimerMode2Row3Spinner: Spinner
    private lateinit var floatingTimerMode2Row4Spinner: Spinner
    private lateinit var floatingTimerTimeFormatSpinner: Spinner
    private lateinit var floatingTimerMahMeterButton: Button
    private lateinit var floatingTimerDischargeSessionMeterButton: Button
    private lateinit var floatingInfoWindowToggle: CheckBox
    private lateinit var floatingInfoWindowAutoCornerShiftToggle: CheckBox
    private lateinit var floatingInfoWindowStatusText: TextView
    private lateinit var floatingInfoWindowPermissionButton: Button
    private lateinit var floatingInfoWindowStyleSpinner: Spinner
    private val floatingInfoWindowChecks = linkedMapOf<String, CheckBox>()
    private val floatingInfoWindowSliders = linkedMapOf<String, Pair<SeekBar, TextView>>()
    private var updatingFloatingInfoWindowControls = false
    private lateinit var batteryPage: ScrollView
    private lateinit var batteryTab: ImageView
    private lateinit var batteryRangeLabel: TextView
    private lateinit var batteryAppAttributedValue: TextView
    private lateinit var batteryDeviceValue: TextView
    private lateinit var batteryRemainingOnValue: TextView
    private lateinit var batteryRemainingOffValue: TextView
    private lateinit var batteryRemainingTotalValue: TextView
    private lateinit var batteryAverageDailyValue: TextView
    private lateinit var batteryAttributionTimeValue: TextView
    private lateinit var batterySampleCountValue: TextView
    private lateinit var batteryUnallocatedValue: TextView
    private lateinit var batteryLegacyValue: TextView
    private lateinit var batteryAdjustedValue: TextView
    private lateinit var batteryEnergyAppAttributedValue: TextView
    private lateinit var batteryEnergyDeviceValue: TextView
    private lateinit var batteryEnergyUnallocatedValue: TextView
    private lateinit var batteryEnergyLegacyValue: TextView
    private lateinit var batteryEnergyAverageDailyValue: TextView
    private lateinit var batteryEnergyAveragePowerValue: TextView
    private lateinit var batteryEnergyAdjustedValue: TextView
    private lateinit var batteryEnergySamplesValue: TextView
    private lateinit var batteryTrendContainer: LinearLayout
    private lateinit var batteryTopAppsContainer: LinearLayout
    private lateinit var batteryMeterStatusText: TextView
    private lateinit var batteryDischargeSessionMeterStatusText: TextView
    private lateinit var batteryIntervalInput: EditText
    private lateinit var clearUserDataTapButton: Button
    private lateinit var clearUserDataProgressText: TextView
    private var clearUserDataTapCount = 0
    private var clearUserDataTapResetRunnable: Runnable? = null
    private val batteryPeriodTabs = linkedMapOf<String, TextView>()
    private lateinit var batteryHealthContent: LinearLayout
    private lateinit var batteryStatsContent: LinearLayout
    private lateinit var batterySubTabBar: LinearLayout
    private lateinit var batteryLiveStatusView: TextView
    private lateinit var batteryLiveLevelView: TextView
    private lateinit var batteryLiveCurrentView: TextView
    private lateinit var batteryLiveSessionView: TextView
    private lateinit var batteryLiveEstimateView: TextView
    private lateinit var batteryLiveChargeAddedView: TextView
    private lateinit var batteryLiveTemperatureView: TextView
    private lateinit var batteryLiveElectricalView: TextView
    private lateinit var batteryLiveRemainingView: TextView
    private lateinit var batteryLiveOnScreenView: TextView
    private lateinit var batteryLiveOffScreenView: TextView
    private lateinit var batteryLiveProgress: ProgressBar
    private lateinit var batteryHealthHistoryView: TextView
    private lateinit var chargingHealthDashboard: HealthDashboardViews
    private lateinit var remainingEstimatedHealthDashboard: HealthDashboardViews
    private lateinit var combinedHealthDashboard: HealthDashboardViews
    private lateinit var batteryHealthCalculateButton: Button
    private var batteryHealthSummaryLastRefreshAt: Long = 0L
    // Dashboard full-charge runtime uses the verified 60-day pooled Remaining Estimated Health
    // median (charging + discharging multi-point samples). Cache it because summary scans sessions.
    private var dashboardRemainingEstimatedHealthCapacityMah: Double? = null
    private var dashboardRemainingEstimatedHealthReadAt: Long = 0L
    private var dashboardRemainingEstimatedHealthLoading = false
    private var dashboardLast30DaysScreenOnEnergy: UsageAnalyticsDb.PowerAverage? = null
    private var dashboardLast30DaysScreenOnEnergyReadAt: Long = 0L
    private var dashboardLast30DaysScreenOnEnergyLoading = false
    private val batteryHealthCalculationExecutor = Executors.newSingleThreadExecutor()
    private val batteryHealthCalculationQueued = AtomicBoolean(false)
    private val batteryHealthCalculationPending = AtomicBoolean(false)
    private var batteryHealthReceiverRegistered = false
    private lateinit var batteryDrillContainer: LinearLayout
    private var selectedBatterySection = "STATS"
    private var batteryDrillYear: Int? = null
    private var batteryDrillMonth: YearMonth? = null
    private var batteryDrillDate: LocalDate? = null
    private var selectedBatteryPeriod = "Today"
    private var customBatteryStartDate: LocalDate? = null
    private var customBatteryEndDate: LocalDate? = null
    private var updatingFloatingTimerModeControls = false
    private var updatingFloatingTimerTimeFormat = false

    private lateinit var homePage: ScrollView
    private lateinit var homeContent: LinearLayout
    private lateinit var homeTab: ImageView
    private lateinit var usbPage: ScrollView
    private lateinit var usagePage: ScrollView
    private lateinit var servicePage: ScrollView
    private lateinit var pageHost: FrameLayout
    private lateinit var hourlyPage: ScrollView
    private lateinit var hourlyProfileContainer: LinearLayout
    private lateinit var hourlyProfileStatus: TextView
    private lateinit var hourlyTimelineContainer: LinearLayout
    private lateinit var hourlyTimelineStatus: TextView
    private lateinit var hourlyTimelineDateButton: Button
    private var hourlyTimelineDate: LocalDate = LocalDate.now()
    private var hourlyProfileLastRenderedDate: LocalDate? = null
    private var hourlyProfileLastRenderedAt: Long = 0L
    private var hourlyTimelineLastRenderedDate: LocalDate? = null
    private var hourlyTimelineLastRenderedAt: Long = 0L
    private val screenHistoryHourValueViews = mutableMapOf<Long, TextView>()
    private val screenHistoryHourNoteViews = mutableMapOf<Long, TextView>()
    private val timelineScreenLineViews = mutableMapOf<Long, TextView>()
    private var historyShowsToday = false
    private var timelineShowsToday = false
    private lateinit var usbTab: ImageView
    private lateinit var usageTab: ImageView
    private lateinit var serviceTab: ImageView
    private lateinit var globalRefreshButton: ImageButton
    private var completedInitialUiRender = false
    @Volatile private var pendingManualRefreshPage: String? = null
    @Volatile private var manualHomeRefreshPending = false
    private lateinit var hourlyTab: ImageView
    private var currentPage = PAGE_HOME
    private var homeLastRefreshAt = 0L
    private var usbHostSupported = true
    private var selectedScreenPeriod: String = "Today"
    private var customScreenStartDate: LocalDate? = null
    private var customScreenEndDate: LocalDate? = null
    private var filterOptions: List<Pair<String, String>> = emptyList()
    private var selectedFilterKey: String = "all"
    private var usageLastRefresh = 0L
    private var activityResumed = false
    // Independent progressive expansion state for the two long usage lists.
    private var appRankingVisibleLimit = INITIAL_USAGE_LIST_LIMIT
    private var recentAppSessionsVisibleLimit = INITIAL_USAGE_LIST_LIMIT
    private var updatingFloatingTimerControl = false
    private val usageMetricViews = mutableMapOf<String, TextView>()
    private val appDurationViews = mutableMapOf<String, TextView>()
    private var unattributedUsageView: TextView? = null
    private var unattributedBatteryView: TextView? = null
    private var lastUnattributedBatteryRefreshAt: Long = 0L
    private val appLabelCache = mutableMapOf<String, String>()
    private val appIconCache = mutableMapOf<String, Drawable.ConstantState?>()

    private data class ResolvedScreenRange(
        val startMillis: Long,
        val endExclusiveMillis: Long,
        val dayCount: Int,
        val label: String
    )

    private data class HealthDashboardViews(
        val value: TextView,
        val indicator: ProgressBar,
        val capacity: TextView,
        val details: TextView
    )

    private val uiHandler = Handler(Looper.getMainLooper())
    // UsageEvents queries and their SQLite writes can be slow on some Android builds.
    // Keep that work away from the UI thread and allow only one Activity-triggered run at a time.
    private val foregroundCollectionExecutor = Executors.newSingleThreadExecutor()
    private val foregroundCollectionQueued = AtomicBoolean(false)
    /** Updates visible duration labels every five seconds; collection remains event/timer driven at ~1 minute. */
    private val usageSecondRefresh = object : Runnable {
        override fun run() {
            if (!activityResumed || !UiAutoRefreshPrefs.isEnabled(this@MainActivity) || currentPage != PAGE_USAGE) return
            try { updateUsageDurationLabels() } catch (_: Exception) { }
            uiHandler.postDelayed(this, DURATION_LABEL_REFRESH_MS)
        }
    }
    private val hourlySecondRefresh = object : Runnable {
        override fun run() {
            if (!activityResumed || !UiAutoRefreshPrefs.isEnabled(this@MainActivity) || currentPage != PAGE_24H) return
            try {
                refreshLiveTimelineHours()
                refresh24HourProfile()
            } catch (_: Exception) { }
            uiHandler.postDelayed(this, LIVE_ANALYTICS_REFRESH_MS)
        }
    }
    private val usbDurationSecondRefresh = object : Runnable {
        override fun run() {
            if (!activityResumed || !UiAutoRefreshPrefs.isEnabled(this@MainActivity) || currentPage != PAGE_USB) return
            try { updateSelectedDeviceDurationLabels() } catch (_: Exception) { }
            uiHandler.postDelayed(this, DURATION_LABEL_REFRESH_MS)
        }
    }
    private val minuteRefresh = object : Runnable {
        override fun run() {
            if (!activityResumed) return
            try {
                val backgroundEnabled = UsageTrackingPrefs.isEnabled(this@MainActivity) && usageCollector.hasUsageAccess()
                val batteryEnabled = BatteryTrackingPrefs.isEnabled(this@MainActivity) && BatteryStatsCollector.hasRequiredPermissions(this@MainActivity)
                val sessionCaptureEnabled = BatterySessionCapturePrefs.isEnabled(this@MainActivity)
                val serviceAlive = UsageTrackingPrefs.isServiceAlive(this@MainActivity)
                if ((backgroundEnabled || batteryEnabled || sessionCaptureEnabled) && !serviceAlive) {
                    try { UsageTrackingService.start(this@MainActivity) } catch (_: Exception) { collectUsageNow() }
                }
                if (!backgroundEnabled || currentPage == PAGE_USAGE || currentPage == PAGE_SERVICE) collectUsageNow()
                if (UiAutoRefreshPrefs.isEnabled(this@MainActivity)) {
                    if (currentPage == PAGE_HOME) refreshHomeDashboard()
                    if (currentPage == PAGE_USB) refreshUsbPage()
                    if (currentPage == PAGE_USAGE) renderUsageAnalytics()
                    if (currentPage == PAGE_24H) refresh24HourProfile()
                    if (currentPage == PAGE_BATTERY) refreshBatteryPage()
                    if (currentPage == PAGE_SERVICE) refreshServicePage()
                }
            } catch (_: Exception) { }
            uiHandler.postDelayed(this, ONE_MINUTE_MS)
        }
    }

    private val dashboardReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!UiAutoRefreshPrefs.isEnabled(this@MainActivity)) return
            when (intent?.action) {
                MonitorService.ACTION_REFRESH -> {
                    if (currentPage == PAGE_HOME) refreshHomeDashboard()
                    if (currentPage == PAGE_USB) refreshUsbPage()
                    if (currentPage == PAGE_SERVICE) refreshServicePage()
                }
                UsageTrackingService.ACTION_USAGE_REFRESH,
                "com.usbtracker.local.COLLECTION_STATUS_CHANGED" -> {
                    usageLastRefresh = System.currentTimeMillis()
                    if (currentPage == PAGE_HOME) refreshHomeDashboard()
                    if (currentPage == PAGE_USAGE) renderUsageAnalytics()
                    if (currentPage == PAGE_BATTERY) refreshBatteryPage()
                    if (currentPage == PAGE_24H) refresh24HourProfile()
                    if (currentPage == PAGE_SERVICE) refreshServicePage()
                }
            }
        }
    }
    private var dashboardReceiverRegistered = false
    private val batteryHealthReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val expectedPlugged = when (intent.action) {
                Intent.ACTION_POWER_CONNECTED -> true
                Intent.ACTION_POWER_DISCONNECTED -> false
                else -> return
            }
            // Let Android publish the matching sticky battery snapshot before recording the boundary.
            uiHandler.postDelayed({
                BatteryHealth.onPowerStateChanged(this@MainActivity, expectedPlugged = expectedPlugged)
                if (currentPage == PAGE_BATTERY && selectedBatterySection == "HEALTH") refreshBatteryHealthLiveCard(forceSummaryRefresh = true)
            }, 350L)
        }
    }
    private val batteryHealthSecondRefresh = object : Runnable {
        override fun run() {
            if (!activityResumed || currentPage != PAGE_BATTERY || selectedBatterySection != "HEALTH") return
            try { refreshBatteryHealthLiveCard() } catch (_: Exception) { }
            uiHandler.postDelayed(this, ONE_SECOND_MS)
        }
    }
    private val REQUEST_CREATE_BACKUP = 7301
    private val REQUEST_RESTORE_BACKUP = 7302

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        database = UsbDatabase(this)
        usageDb = UsageAnalyticsDb(this)
        usageCollector = UsageEventCollector(this, usageDb)
        selectedUsageSection = savedInstanceState?.getString(STATE_USAGE_SECTION)
            ?.takeIf { it == SECTION_APP_USAGE || it == SECTION_SCREEN_HISTORY }
            ?: SECTION_APP_USAGE
        selectedBatteryPeriod = savedInstanceState?.getString(STATE_BATTERY_PERIOD)
            ?.takeIf { it in setOf("Today", "Week", "Month", "Year", "Lifetime", "Custom") }
            ?: "Today"
        selectedBatterySection = savedInstanceState?.getString(STATE_BATTERY_SECTION)
            ?.takeIf { it == "STATS" || it == "HEALTH" } ?: "STATS"
        batteryDrillYear = savedInstanceState?.getInt(STATE_BATTERY_DRILL_YEAR)?.takeIf { it != 0 }
        batteryDrillMonth = savedInstanceState?.getString(STATE_BATTERY_DRILL_MONTH)?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
        batteryDrillDate = savedInstanceState?.getString(STATE_BATTERY_DRILL_DATE)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        customBatteryStartDate = savedInstanceState?.getString(STATE_BATTERY_START)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        customBatteryEndDate = savedInstanceState?.getString(STATE_BATTERY_END)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        UsageCompactionScheduler.enqueue(this, force = true)
        window.statusBarColor = COLOR_BG
        window.navigationBarColor = COLOR_BG
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            // Dark theme: keep status/navigation bar icons light on the deep-navy bars.
            window.decorView.systemUiVisibility = 0
        }
        setContentView(createDashboard())
        // The first-run wizard owns the notification request on its first pass. Avoid
        // launching the runtime prompt and the wizard on top of each other.
        if (!PermissionWizardPrefs.shouldPrompt(this)) requestNotificationPermissionIfNeeded()

        usbHostSupported = packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
        if (Prefs.isMonitoringEnabled(this)) {
            startMonitorService()
            MonitorRecoveryScheduler.ensureScheduled(this)
        }
        showPage(savedInstanceState?.getString(STATE_PAGE) ?: PAGE_HOME)
        if (savedInstanceState == null && PermissionWizardPrefs.shouldPrompt(this)) {
            PermissionWizardPrefs.markPrompted(this)
            Handler(Looper.getMainLooper()).post {
                if (!isFinishing) startActivity(Intent(this, PermissionSetupWizardActivity::class.java))
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!dashboardReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(MonitorService.ACTION_REFRESH)
                addAction(UsageTrackingService.ACTION_USAGE_REFRESH)
                addAction("com.usbtracker.local.COLLECTION_STATUS_CHANGED")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(dashboardReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(dashboardReceiver, filter)
            }
            dashboardReceiverRegistered = true
        }
        if (!batteryHealthReceiverRegistered) {
            val batteryFilter = IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(batteryHealthReceiver, batteryFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(batteryHealthReceiver, batteryFilter)
            }
            batteryHealthReceiverRegistered = true
        }
    }

    override fun onResume() {
        super.onResume()
        FloatingTimerPrefs.setMainUiVisible(this, true)
        activityResumed = true
        BatteryHealth.ensureSessionStarted(this)
        val usageBackgroundEnabled = UsageTrackingPrefs.isEnabled(this) && usageCollector.hasUsageAccess()
        val batteryBackgroundEnabled = BatteryTrackingPrefs.isEnabled(this) && BatteryStatsCollector.hasRequiredPermissions(this)
        if (usageBackgroundEnabled || batteryBackgroundEnabled || BatterySessionCapturePrefs.isEnabled(this)) {
            MonitorRecoveryScheduler.ensureScheduled(this)
            try { UsageTrackingService.start(this) } catch (_: Exception) { collectUsageNow() }
        } else {
            try { collectUsageNow() } catch (_: Exception) { }
        }
        if (UiAutoRefreshPrefs.isEnabled(this) || !completedInitialUiRender) {
            if (!completedInitialUiRender && currentPage == PAGE_HOME) manualHomeRefreshPending = true
            refreshCurrentPageData()
            completedInitialUiRender = true
        }
        syncFloatingTimerService()
        uiHandler.removeCallbacks(minuteRefresh)
        uiHandler.postDelayed(minuteRefresh, ONE_MINUTE_MS)
        syncUiAutoRefreshSchedulers()
        // Live Battery Health is intentionally independent of the general UI auto-refresh switch.
        startBatteryHealthSecondRefreshIfVisible(forceSummaryRefresh = true)
    }

    override fun onPause() {
        FloatingTimerPrefs.setMainUiVisible(this, false)
        activityResumed = false
        uiHandler.removeCallbacks(minuteRefresh)
        uiHandler.removeCallbacks(usageSecondRefresh)
        uiHandler.removeCallbacks(hourlySecondRefresh)
        uiHandler.removeCallbacks(usbDurationSecondRefresh)
        uiHandler.removeCallbacks(batteryHealthSecondRefresh)
        super.onPause()
    }

    override fun onStop() {
        if (dashboardReceiverRegistered) {
            try { unregisterReceiver(dashboardReceiver) } catch (_: IllegalArgumentException) { }
            dashboardReceiverRegistered = false
        }
        if (batteryHealthReceiverRegistered) {
            try { unregisterReceiver(batteryHealthReceiver) } catch (_: IllegalArgumentException) { }
            batteryHealthReceiverRegistered = false
        }
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_PAGE, currentPage)
        outState.putString(STATE_USAGE_SECTION, selectedUsageSection)
        outState.putString(STATE_BATTERY_PERIOD, selectedBatteryPeriod)
        outState.putString(STATE_BATTERY_SECTION, selectedBatterySection)
        outState.putInt(STATE_BATTERY_DRILL_YEAR, batteryDrillYear ?: 0)
        outState.putString(STATE_BATTERY_DRILL_MONTH, batteryDrillMonth?.toString())
        outState.putString(STATE_BATTERY_DRILL_DATE, batteryDrillDate?.toString())
        outState.putString(STATE_BATTERY_START, customBatteryStartDate?.toString())
        outState.putString(STATE_BATTERY_END, customBatteryEndDate?.toString())
        super.onSaveInstanceState(outState)
    }

    private fun createDashboard(): View {
        val root = FrameLayout(this).apply {
            setBackgroundColor(COLOR_BG)
            clipChildren = false
            clipToPadding = false
        }

        // No branded top header: let each page use the full area immediately below the
        // Android status bar. Settings is now a normal bottom-navigation destination.
        pageHost = FrameLayout(this)
        val pageHostParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ).apply {
            setMargins(dp(15), dp(48), dp(15), 0)
        }
        root.addView(pageHost, pageHostParams)

        globalRefreshButton = ImageButton(this).apply {
            setImageResource(R.drawable.ic_refresh)
            imageTintList = android.content.res.ColorStateList.valueOf(COLOR_ACCENT_DARK)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_SURFACE)
                setStroke(dp(1), COLOR_BORDER)
            }
            contentDescription = "Refresh current page"
            tooltipText = "Refresh current page"
            isClickable = true
            isFocusable = true
            setOnClickListener { refreshVisiblePageManually() }
        }
        root.addView(globalRefreshButton, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(4)
            marginEnd = dp(17)
        })

        // Build Home first; the four detailed destinations remain lazy-created.
        homePage = createHomePage()
        pageHost.addView(homePage, dashboardPageLayoutParams())

        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(23, 38, 54), Color.rgb(9, 18, 30))
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.rgb(53, 81, 104))
            }
            setPadding(dp(4), dp(3), dp(4), dp(3))
            elevation = dp(18).toFloat()
            clipToOutline = true
            clipChildren = true
            clipToPadding = true
        }
        homeTab = navTab(R.drawable.ic_nav_home, "Home", true)
        usbTab = navTab(R.drawable.ic_nav_usb, "USB", false)
        usageTab = navTab(R.drawable.ic_nav_screen, "Usage", false)
        batteryTab = navTab(R.drawable.ic_nav_battery, "Battery", false)
        hourlyTab = navTab(R.drawable.ic_nav_24h, "24-hour analytics", false)
        serviceTab = navTab(R.drawable.ic_nav_service, "Settings", false)

        fun addDestination(icon: ImageView, label: String, page: String) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                // Keep six icons inside the narrow 60%-width dock without clipping.
                setPadding(0, dp(2), 0, dp(2))
                isClickable = true
                isFocusable = true
                isSoundEffectsEnabled = true
                minimumWidth = 0
                minimumHeight = dp(44)
                contentDescription = label
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                foreground = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(Color.argb(54, 111, 220, 206)),
                    null,
                    GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(18).toFloat()
                        setColor(Color.WHITE)
                    }
                )
                setOnClickListener { showPage(page) }
                // The icon and its full-height parent invoke the same destination. The
                // parent's 44dp minimum height keeps the compact dock touch-accessible.
                icon.apply {
                    isClickable = true
                    isFocusable = true
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                    setOnClickListener { showPage(page) }
                    background = android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(Color.argb(70, 111, 220, 206)),
                        null,
                        GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(Color.WHITE)
                        }
                    )
                }
                addView(icon, LinearLayout.LayoutParams(dp(32), dp(32)))
            }
            nav.addView(item, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            styleTab(icon, page == PAGE_HOME)
        }
        addDestination(homeTab, "Home", PAGE_HOME)
        addDestination(usbTab, "USB", PAGE_USB)
        addDestination(usageTab, "Usage", PAGE_USAGE)
        addDestination(batteryTab, "Battery", PAGE_BATTERY)
        addDestination(hourlyTab, "24H", PAGE_24H)
        addDestination(serviceTab, "Settings", PAGE_SERVICE)

        val currentNavWidth = minOf(dp(390), (resources.displayMetrics.widthPixels - dp(40)).coerceAtLeast(dp(280)))
        val navWidth = (currentNavWidth * 0.60f).toInt().coerceAtLeast(dp(216))
        val navParams = FrameLayout.LayoutParams(
            navWidth,
            dp(54),
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply {
            bottomMargin = dp(12)
        }
        root.addView(nav, navParams)
        nav.bringToFront()
        return root
    }

    private fun dashboardPageLayoutParams() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )

    /** Creates a page on first use instead of building the detailed destination trees at launch. */
    private fun ensurePageCreated(page: String) {
        if (!::pageHost.isInitialized) return
        when (page) {
            PAGE_HOME -> if (!::homePage.isInitialized) {
                homePage = createHomePage()
                pageHost.addView(homePage, dashboardPageLayoutParams())
            }
            PAGE_USB -> if (!::usbPage.isInitialized) {
                usbPage = createUsbPage()
                pageHost.addView(usbPage, dashboardPageLayoutParams())
            }
            PAGE_USAGE -> if (!::usagePage.isInitialized) {
                usagePage = createUsagePage()
                pageHost.addView(usagePage, dashboardPageLayoutParams())
            }
            PAGE_BATTERY -> if (!::batteryPage.isInitialized) {
                batteryPage = createBatteryPage()
                pageHost.addView(batteryPage, dashboardPageLayoutParams())
            }
            PAGE_24H -> if (!::hourlyPage.isInitialized) {
                hourlyPage = create24HourPage()
                pageHost.addView(hourlyPage, dashboardPageLayoutParams())
            }
            PAGE_SERVICE -> if (!::servicePage.isInitialized) {
                servicePage = createServicePage()
                pageHost.addView(servicePage, dashboardPageLayoutParams())
            }
        }
    }

    /** Updates only the visible page; hidden pages are left untouched until opened. */
    private fun refreshCurrentPageData() {
        when (currentPage) {
            PAGE_HOME -> if (::homeContent.isInitialized) refreshHomeDashboard(force = true)
            PAGE_USB -> if (::usbPage.isInitialized) refreshUsbPage()
            PAGE_USAGE -> if (::usagePage.isInitialized) renderUsageAnalytics()
            PAGE_BATTERY -> if (::batteryPage.isInitialized) refreshBatteryPage()
            PAGE_24H -> if (::hourlyPage.isInitialized) refresh24HourProfile(force = true)
            PAGE_SERVICE -> if (::servicePage.isInitialized) refreshServicePage()
        }
    }

    private fun createHomePage(): ScrollView {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        homeContent = pageContent()
        scroll.addView(homeContent)
        renderHomeDashboard()
        return scroll
    }

    /**
     * Loads the verified pooled remaining Estimated health capacity off the UI thread for the
     * 100%-battery runtime card. The estimate is refreshed every five minutes and never inferred
     * from design capacity or the separate Charging Health estimate.
     */
    private fun requestDashboardRemainingEstimatedHealthCapacity(now: Long) {
        if (dashboardRemainingEstimatedHealthLoading ||
            (dashboardRemainingEstimatedHealthReadAt > 0L && now - dashboardRemainingEstimatedHealthReadAt < 5L * 60L * 1000L)) return
        dashboardRemainingEstimatedHealthLoading = true
        dashboardRemainingEstimatedHealthReadAt = now
        try {
            batteryHealthCalculationExecutor.execute {
                val capacity = runCatching {
                    BatteryHealth.summary(applicationContext, System.currentTimeMillis()).remainingEstimatedHealth.estimateMah
                }.getOrNull()
                uiHandler.post {
                    dashboardRemainingEstimatedHealthLoading = false
                    dashboardRemainingEstimatedHealthCapacityMah = capacity
                    dashboardRemainingEstimatedHealthReadAt = System.currentTimeMillis()
                    if (!isFinishing && !isDestroyed && currentPage == PAGE_HOME &&
                        (UiAutoRefreshPrefs.isEnabled(this@MainActivity) || manualHomeRefreshPending)) {
                        refreshHomeDashboard(force = true)
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            dashboardRemainingEstimatedHealthLoading = false
            dashboardRemainingEstimatedHealthReadAt = 0L
        }
    }

    /** Loads the rolling 30-day screen-on energy average off the UI thread and caches it. */
    private fun requestDashboardLast30DaysScreenOnEnergy(now: Long) {
        if (dashboardLast30DaysScreenOnEnergyLoading ||
            (dashboardLast30DaysScreenOnEnergyReadAt > 0L &&
                now - dashboardLast30DaysScreenOnEnergyReadAt < 5L * 60L * 1000L)) return
        dashboardLast30DaysScreenOnEnergyLoading = true
        dashboardLast30DaysScreenOnEnergyReadAt = now
        try {
            batteryHealthCalculationExecutor.execute {
                val average = runCatching {
                    val start = (now - 30L * 24L * 60L * 60L * 1000L).coerceAtLeast(0L)
                    usageDb.screenOnPowerAverage(start, now + 1L)
                }.getOrNull()
                uiHandler.post {
                    dashboardLast30DaysScreenOnEnergyLoading = false
                    dashboardLast30DaysScreenOnEnergy = average
                    dashboardLast30DaysScreenOnEnergyReadAt = System.currentTimeMillis()
                    if (!isFinishing && !isDestroyed && currentPage == PAGE_HOME &&
                        (UiAutoRefreshPrefs.isEnabled(this@MainActivity) || manualHomeRefreshPending)) {
                        refreshHomeDashboard(force = true)
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            dashboardLast30DaysScreenOnEnergyLoading = false
            dashboardLast30DaysScreenOnEnergyReadAt = 0L
        }
    }

    /** Rebuilds the overview from existing permanent/raw aggregates; it never changes collection state. */
    private fun refreshHomeDashboard(force: Boolean = false) {
        if (!::homeContent.isInitialized || !::usageDb.isInitialized || !::database.isInitialized) return
        val now = System.currentTimeMillis()
        if (!force && now - homeLastRefreshAt < 5_000L) return
        val oldY = if (::homePage.isInitialized) homePage.scrollY else 0
        renderHomeDashboard()
        if (::homePage.isInitialized) homePage.post { homePage.scrollTo(0, oldY) }
    }

    private fun renderHomeDashboard() {
        if (!::homeContent.isInitialized) return
        homeLastRefreshAt = System.currentTimeMillis()
        homeContent.removeAllViews()
        val now = homeLastRefreshAt
        requestDashboardRemainingEstimatedHealthCapacity(now)
        requestDashboardLast30DaysScreenOnEnergy(now)
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val todayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val screenTotals = runCatching { usageDb.screenTotals(now) }.getOrNull()
        val apps = runCatching { usageDb.appTotals(todayStart, now) }.getOrDefault(emptyList())
        // Use the existing same-hour reconciliation result so Home displays the exact matched,
        // unallocated, legacy and adjusted totals used by the detailed Battery analytics page.
        val reconciliation = runCatching {
            usageDb.batteryReconciliationBetween(todayStart, now + 1L, now)
        }.getOrNull()
        val appBattery = reconciliation?.apps.orEmpty()
        val appMah = reconciliation?.appAttributedMah ?: 0.0
        val appJoules = reconciliation?.appAttributedJoules ?: 0.0
        val attributionMillis = reconciliation?.appAttributionMillis ?: 0L
        val appSamples = reconciliation?.appAttributionSampleCount ?: 0
        val energySamples = reconciliation?.appEnergySampleCount ?: 0
        val deviceEnergySamples = reconciliation?.deviceEnergySampleCount ?: 0
        val deviceMah = reconciliation?.takeIf { it.deviceSampleCount > 0 }?.deviceDischargeMah
        val unallocatedMah = reconciliation?.takeIf { it.deviceSampleCount > 0 }?.unallocatedDeviceMah
        val unmatchedLegacyMah = reconciliation?.unmatchedLegacyAppMah
        val adjustedOverMah = reconciliation?.adjustedOverAttributionMah
        val deviceJoules = reconciliation?.takeIf { deviceEnergySamples > 0 }?.deviceDischargeJoules
        val unallocatedJoules = reconciliation?.takeIf { deviceEnergySamples > 0 }?.unallocatedDeviceJoules
        val usb = runCatching { database.getStats(now) }.getOrNull()
        val charging = runCatching { database.getPowerStats(now) }.getOrNull()
        val live = runCatching { BatteryHealth.liveState(this) }.getOrNull()
        val runtimeTelemetry = BatteryTelemetryEngine.latest()
        val todayScreenOnEnergy = runCatching {
            usageDb.screenOnPowerAverage(todayStart, now + 1L)
        }.getOrNull()
        val last30DaysScreenOnEnergy = dashboardLast30DaysScreenOnEnergy
        val todayScreenOnRemaining = RuntimePredictionEngine.predictScreenOn(
            runtimeTelemetry, now, todayScreenOnEnergy
        )
        val fullBatteryScreenOnRuntime = RuntimePredictionEngine.predictFullBatteryScreenOn(
            runtimeTelemetry, now, dashboardRemainingEstimatedHealthCapacityMah, last30DaysScreenOnEnergy
        )

        homeContent.addView(text("OVERVIEW  ·  ${today.format(DateTimeFormatter.ofPattern("EEE, d MMM", Locale.getDefault()))}", 10, COLOR_ACCENT, true).apply {
            letterSpacing = 0.08f
        }.withTop(7))
        homeContent.addView(text("Your device at a glance", 24, COLOR_TEXT, true).withTop(4))
        homeContent.addView(text("Live status and today's recorded activity", 12, COLOR_MUTED, false).withTop(3))

        // Live battery hero. Values come directly from the same cached health/session model as Battery > Live monitor.
        val batteryHero = card().apply {
            setPadding(dp(16), dp(15), dp(16), dp(15))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(19, 53, 62), COLOR_SURFACE, Color.rgb(15, 28, 42))).apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.rgb(47, 104, 111))
            }
        }
        val heroHeader = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        heroHeader.addView(text("◉  LIVE BATTERY", 10, COLOR_ACCENT_DARK, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val stateLabel = when {
            live == null -> "Reading unavailable"
            live.status == "Charging" -> "Charging"
            live.status == "Full" -> "Full"
            live.plugged -> "Externally powered"
            else -> "Discharging"
        }
        val stateColor = when (stateLabel) {
            "Charging", "Full" -> COLOR_GREEN
            "Discharging" -> COLOR_ACCENT_DARK
            else -> COLOR_MUTED
        }
        heroHeader.addView(statusPill(stateLabel, stateColor))
        batteryHero.addView(heroHeader)

        val batteryValue = live?.let { "${it.level}%" } ?: "—"
        batteryHero.addView(text(batteryValue, 36, COLOR_TEXT, true).withTop(5))
        batteryHero.addView(text(live?.let { "${it.status}  ·  ${it.source}" } ?: "Battery telemetry is not available yet", 12, COLOR_MUTED, false).withTop(1))
        val levelProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = live?.level ?: 0
            progressTintList = android.content.res.ColorStateList.valueOf(COLOR_ACCENT)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(42, 58, 74))
        }
        batteryHero.addView(levelProgress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(7)).apply { topMargin = dp(10) })
        val sensorRow = horizontalRow().apply { gravity = Gravity.TOP }
        fun sensorColumn(label: String, value: String): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(label, 9, COLOR_MUTED, true))
            addView(text(value, 14, COLOR_TEXT, true).withTop(3))
        }
        sensorRow.addView(sensorColumn("REMAINING CHARGE", live?.chargeCounterMah?.let { "${formatBatteryMah(it)} mAh" } ?: "Unavailable"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sensorRow.addView(sensorColumn("CURRENT", live?.currentMa?.let { "${String.format(Locale.getDefault(), "%+.0f", it)} mA" } ?: "Unavailable"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sensorRow.addView(sensorColumn("VOLTAGE", live?.voltageV?.let { "${String.format(Locale.getDefault(), "%.3f", it)} V" } ?: "Unavailable"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        batteryHero.addView(sensorRow.withTop(13))
        val extra = buildList {
            live?.temperatureC?.let { add("${String.format(Locale.getDefault(), "%.1f", it)} °C") }
            live?.cycleCount?.let { add("$it cycles") }
            live?.currentMa?.let { current -> live.voltageV?.let { add("${String.format(Locale.getDefault(), "%.2f", kotlin.math.abs(current) * it / 1000.0)} W") } }
        }.joinToString("  ·  ").ifBlank { "Temperature, cycle count and power appear when Android provides them" }
        batteryHero.addView(text(extra, 10, COLOR_MUTED, false).withTop(9))
        homeContent.addView(batteryHero.withTop(13))

        homeContent.addView(sectionTitle("Today's activity").withTop(18))
        val activityRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun metricTile(icon: String, label: String, value: String, detail: String = ""): LinearLayout = card().apply {
            setPadding(dp(12), dp(12), dp(12), dp(12))
            addView(text("$icon  $label", 10, COLOR_MUTED, true))
            addView(text(value, 20, COLOR_TEXT, true).withTop(6))
            if (detail.isNotBlank()) addView(text(detail, 9, COLOR_MUTED, false).withTop(3))
        }
        fun addMetricPair(left: View, right: View) {
            val row = horizontalRow().apply { gravity = Gravity.TOP }
            row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) })
            row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) })
            activityRows.addView(row.withBottom(9))
        }
        addMetricPair(
            metricTile("◫", "Screen time", screenTotals?.today?.let { formatUsageDuration(it) } ?: "Unavailable", "Today · screen interactive"),
            metricTile("▦", "Apps recorded", apps.size.toString(), "Foreground apps today")
        )
        addMetricPair(
            metricTile("▤", "App-attributed", if (appBattery.isEmpty()) "Unavailable" else "${formatBatteryMah(appMah)} mAh", "${appSamples} samples · ${formatUsageDuration(attributionMillis)}"),
            metricTile("▣", "Device discharge", deviceMah?.let { "${formatBatteryMah(it)} mAh" } ?: "Unavailable", "${reconciliation?.deviceSampleCount ?: 0} device samples")
        )
        addMetricPair(
            metricTile("⌁", "USB insertions", usb?.today?.toString() ?: "Unavailable", "${usb?.currentlyConnected ?: 0} connected · ${usb?.uniqueModels ?: 0} models"),
            metricTile("⚡", "Charging sessions", charging?.today?.toString() ?: "Unavailable", "${charging?.usb ?: 0} USB · ${charging?.ac ?: 0} AC · ${charging?.wireless ?: 0} wireless")
        )
        val screenPredictionDetail = if (todayScreenOnRemaining.status == RuntimePredictionEngine.Status.READY) {
            "Today's screen-on energy · ${formatUsageDuration(todayScreenOnRemaining.coverageMillis)} covered"
        } else {
            "Uses today's measured screen-on energy only"
        }
        val fullCapacityDetail = dashboardRemainingEstimatedHealthCapacityMah?.let {
            val coverage = last30DaysScreenOnEnergy?.coverageMillis ?: 0L
            val coverageText = if (coverage > 0L) "${formatUsageDuration(coverage)} covered" else "collecting screen-on history"
            "30-day screen-on average · $coverageText · remaining Estimated health ${formatBatteryMah(it)} mAh"
        } ?: "Waiting for a verified remaining Estimated health capacity"
        addMetricPair(
            metricTile(
                "◷", "Screen-on remaining",
                todayScreenOnRemaining.displayValue { formatUsageDuration(it) },
                screenPredictionDetail
            ),
            metricTile(
                "100%", "Screen-on time at 100%",
                fullBatteryScreenOnRuntime.displayValue { formatUsageDuration(it) },
                fullCapacityDetail
            )
        )
        homeContent.addView(activityRows.withTop(8))

        val accountingCard = card().apply { setPadding(dp(14), dp(13), dp(14), dp(13)) }
        accountingCard.addView(text("◈  BATTERY ATTRIBUTION TODAY", 11, COLOR_ACCENT_DARK, true))
        fun accountingRow(label: String, value: String, emphasize: Boolean = false) {
            val row = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(text(label, 11, COLOR_MUTED, false), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(text(value, 12, if (emphasize) COLOR_TEXT else COLOR_ACCENT_DARK, true))
            accountingCard.addView(row.withTop(8))
        }
        accountingRow("Whole-device discharge", deviceMah?.let { "${formatBatteryMah(it)} mAh" } ?: "Unavailable", true)
        accountingRow("Reconciled app attribution", reconciliation?.let { "${formatBatteryMah(appMah)} mAh" } ?: "Unavailable")
        accountingRow("Unallocated device discharge", unallocatedMah?.let { "${formatBatteryMah(it)} mAh" } ?: "Unavailable")
        accountingRow("Legacy / unmatched app estimates", unmatchedLegacyMah?.let { "${formatBatteryMah(it)} mAh" } ?: "Unavailable")
        accountingRow("Adjusted over-attribution", adjustedOverMah?.let { "${formatBatteryMah(it)} mAh" } ?: "Unavailable")
        accountingRow("Whole-device energy", deviceJoules?.let { formatBatteryEnergy(it) } ?: "Unavailable")
        accountingRow("App-attributed energy", if (energySamples > 0) formatBatteryEnergy(appJoules) else "Unavailable")
        accountingRow("Unallocated device energy", unallocatedJoules?.let { formatBatteryEnergy(it) } ?: "Unavailable")
        accountingRow("On battery", if (attributionMillis > 0L) formatUsageDuration(attributionMillis) else "Unavailable")
        accountingRow("App energy sample allocations", energySamples.toString())
        accountingRow("Device energy samples", deviceEnergySamples.toString())
        accountingRow("App battery samples", appSamples.toString())
        accountingRow("Device battery samples", reconciliation?.deviceSampleCount?.toString() ?: "Unavailable")
        val accountingNote = if (deviceMah == null) "Whole-device matched battery data is not available for today yet." else
            "App values are foreground-attributed estimates reconciled against matched whole-device discharge. Legacy/unmatched estimates and adjusted over-attribution are shown separately. Energy is available only for intervals with valid energy measurements."
        accountingCard.addView(text(accountingNote, 10, COLOR_MUTED, false).withTop(10))
        homeContent.addView(accountingCard.withTop(9))

        val topAppsCard = card().apply { setPadding(dp(14), dp(13), dp(14), dp(13)) }
        val topAppsHeader = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        topAppsHeader.addView(text("▦  TOP APPS TODAY", 11, COLOR_ACCENT_DARK, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topAppsHeader.addView(text("View all  →", 10, COLOR_ACCENT, true).apply {
            isClickable = true
            setOnClickListener { showPage(PAGE_USAGE) }
        })
        topAppsCard.addView(topAppsHeader)
        val topPackages = apps.take(3)
        if (topPackages.isEmpty()) {
            topAppsCard.addView(text("No app foreground sessions recorded today.", 11, COLOR_MUTED, false).withTop(9))
        } else {
            topPackages.forEach { app ->
                val usageLine = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
                val icon = ImageView(this).apply {
                    setImageDrawable(applicationIcon(app.packageName))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                usageLine.addView(icon, LinearLayout.LayoutParams(dp(32), dp(32)))
                val nameColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(9), 0, 0, 0) }
                nameColumn.addView(text(applicationLabel(app.packageName), 12, COLOR_TEXT, true))
                nameColumn.addView(text(formatUsageDuration(app.millis), 10, COLOR_MUTED, false).withTop(2))
                usageLine.addView(nameColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val batteryLine = appBattery[app.packageName]?.let { "${formatBatteryMah(it.consumedMah)} mAh" } ?: "— mAh"
                usageLine.addView(text(batteryLine, 10, COLOR_ACCENT_DARK, true))
                topAppsCard.addView(usageLine.withTop(10))
            }
        }
        homeContent.addView(topAppsCard.withTop(9))

        val servicesCard = card().apply { setPadding(dp(14), dp(13), dp(14), dp(13)) }
        val serviceHeader = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        serviceHeader.addView(text("◉  SERVICE STATUS", 11, COLOR_ACCENT_DARK, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        serviceHeader.addView(text("Manage  →", 10, COLOR_ACCENT, true).apply {
            isClickable = true
            setOnClickListener { showPage(PAGE_SERVICE) }
        })
        servicesCard.addView(serviceHeader)
        val usageAccess = runCatching { usageCollector.hasUsageAccess() }.getOrDefault(false)
        val services = listOf(
            Triple("USB & charging monitor", if (!Prefs.isMonitoringEnabled(this)) "Off" else if (Prefs.isServiceAlive(this)) "Running" else "Enabled · starting", Prefs.isMonitoringEnabled(this) && Prefs.isServiceAlive(this)),
            Triple("Usage Access", if (usageAccess) "Allowed" else "Permission needed", usageAccess),
            Triple("Background app updates", if (!UsageTrackingPrefs.isEnabled(this)) "Off" else if (UsageTrackingPrefs.isServiceAlive(this)) "Running" else "Enabled · waiting", UsageTrackingPrefs.isEnabled(this) && UsageTrackingPrefs.isServiceAlive(this)),
            Triple("Battery collection", if (BatteryTrackingPrefs.isEnabled(this)) "Enabled" else "Off", BatteryTrackingPrefs.isEnabled(this)),
            Triple("Foreground detector", if (ForegroundAccessibilityState.isAvailable(this)) "Connected" else if (ForegroundAccessibilityState.isEnabled(this)) "Enabled · not connected" else "Off", ForegroundAccessibilityState.isAvailable(this)),
            Triple("Auto recovery", if (Prefs.isAutoRecoveryEnabled(this)) "Enabled" else "Off", Prefs.isAutoRecoveryEnabled(this)),
            Triple("Floating timer", if (!FloatingTimerPrefs.isEnabled(this)) "Off" else if (FloatingTimerPrefs.isOverlayHeartbeatFresh(this)) "Running" else "Enabled · waiting", FloatingTimerPrefs.isOverlayHeartbeatFresh(this))
        )
        services.forEach { (label, status, active) ->
            val row = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(text(label, 11, COLOR_MUTED, false), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(statusPill(status, if (active) COLOR_GREEN else COLOR_AMBER))
            servicesCard.addView(row.withTop(9))
        }
        homeContent.addView(servicesCard.withTop(9))

        val shortcuts = horizontalRow().apply { gravity = Gravity.CENTER }
        fun shortcut(label: String, destination: String, icon: String) = TextView(this).apply {
            text = "$icon  $label"
            textSize = 11f
            setTextColor(COLOR_ACCENT_DARK)
            gravity = Gravity.CENTER
            background = rounded(COLOR_SURFACE, COLOR_BORDER, 14)
            setPadding(dp(10), dp(11), dp(10), dp(11))
            isClickable = true
            isFocusable = true
            setOnClickListener { showPage(destination) }
        }
        shortcuts.addView(shortcut("USB", PAGE_USB, "⌁"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) })
        shortcuts.addView(shortcut("Usage", PAGE_USAGE, "▦"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(3); marginEnd = dp(3) })
        shortcuts.addView(shortcut("Battery", PAGE_BATTERY, "▣"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) })
        homeContent.addView(shortcuts.withTop(13))
    }

    private fun statusPill(label: String, color: Int): TextView = text(label, 9, color, true).apply {
        setPadding(dp(9), dp(5), dp(9), dp(5))
        background = rounded(Color.argb(28, Color.red(color), Color.green(color), Color.blue(color)),
            Color.argb(90, Color.red(color), Color.green(color), Color.blue(color)), 20)
        gravity = Gravity.CENTER
        maxLines = 1
    }

    private fun styleStatusPill(view: TextView, color: Int) {
        view.setTextColor(color)
        view.background = rounded(Color.argb(28, Color.red(color), Color.green(color), Color.blue(color)),
            Color.argb(90, Color.red(color), Color.green(color), Color.blue(color)), 20)
    }

    private fun createUsbPage(): ScrollView {
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        val root = pageContent()
        scroll.addView(root)

        root.addView(infoHeader("USB & Charging",
            "Tracks USB host-mode connections such as DACs, flash drives, keyboards, mice and hubs. Charging sessions are tracked separately. On HyperOS, Autostart and unrestricted battery use can improve background reliability.", 17, COLOR_TEXT, true).withTop(8))
        root.addView(sectionTitle("USB connection statistics").withTop(17))
        val rowOne = horizontalRow()
        val rowTwo = horizontalRow()
        todayValue = addStat(rowOne, "Today")
        weekValue = addStat(rowOne, "This week")
        monthValue = addStat(rowTwo, "This month")
        lifetimeValue = addStat(rowTwo, "Lifetime")
        root.addView(rowOne.withTop(9))
        root.addView(rowTwo.withTop(8))
        infoText = text("Currently connected: 0  •  USB models seen: 0", 12, COLOR_MUTED, false)
        root.addView(infoText.withTop(9))

        root.addView(infoHeader("USB devices and insertion counts",
            "Select a device to see its connection-time totals and history. Android may identify a device by its observed USB port when no unique serial number is available; its identity may change if Android assigns another port after reconnection.", 17, COLOR_TEXT, true).withTop(20))
        deviceFilterSpinner = Spinner(this)
        deviceFilterSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position in filterOptions.indices) {
                    val next = filterOptions[position].first
                    if (selectedFilterKey != next) {
                        selectedFilterKey = next
                        renderHistory()
                        if (::database.isInitialized && ::deviceDurationContainer.isInitialized) {
                            try { renderSelectedDeviceDuration(database.getDeviceSummaries()) } catch (_: Exception) { }
                        }
                    }
                }
            }
        }
        root.addView(deviceFilterSpinner.withTop(5))
        deviceDurationContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(deviceDurationContainer.withTop(7))
        deviceContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(deviceContainer.withTop(7))

        root.addView(infoHeader("Chargers and power connections",
            "Android reports power categories such as USB, AC and wireless; it does not expose the exact charger brand or model.", 17, COLOR_TEXT, true).withTop(18))
        chargingContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(chargingContainer.withTop(7))

        root.addView(sectionTitle("Connected right now").withTop(18))
        activeContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(activeContainer.withTop(7))

        historyTitle = sectionTitle("Recent USB connection history")
        root.addView(infoTitleRow(historyTitle,
            "Connection records are stored locally on this phone. Export a CSV from this page to keep a separate copy.").withTop(18))
        historyContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(historyContainer.withTop(7))

        val exportButton = Button(this).apply {
            isAllCaps = false
            text = "Export USB and charging history as CSV"
            setOnClickListener { exportCsv() }
        }
        root.addView(exportButton.withTop(12))
        // Detailed USB scope and device-specific background guidance are available from the page info icon.
        return scroll
    }

    private fun createUsagePage(): ScrollView {
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        val root = pageContent()
        scroll.addView(root)

        root.addView(infoHeader("Screen & app analytics",
            "Screen-on duration and foreground app usage share one time filter. Always-On Display is excluded. Usage Access or the foreground-window detector is needed for app attribution. On this page, visible duration labels update each second; background collection is requested periodically and may be delayed by Android.", 17, COLOR_TEXT, true).withTop(8))

        usageRefreshText = text("Last refreshed: not yet", 11, COLOR_MUTED, false)
        root.addView(usageRefreshText.withTop(9))
        root.addView(infoHeader("Screen time and app use",
            "The summary and both history tabs use the same selected period. App time represents foreground use, not background process execution.", 17, COLOR_TEXT, true).withTop(17))
        usageStatsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(usageStatsContainer.withTop(8))

        // Keep App Usage and Screen On History as sibling tabs. Only the active panel is
        // visible, so the Lifetime page does not become one very long combined report.
        val sectionTabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rounded(COLOR_SURFACE, COLOR_BORDER, 17)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        appUsageSectionTab = usageSectionTab("App Usage", selectedUsageSection == SECTION_APP_USAGE).apply {
            setOnClickListener { setSelectedUsageSection(SECTION_APP_USAGE) }
        }
        screenHistorySectionTab = usageSectionTab("Screen On History", selectedUsageSection == SECTION_SCREEN_HISTORY).apply {
            setOnClickListener { setSelectedUsageSection(SECTION_SCREEN_HISTORY) }
        }
        val sectionTabParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply {
            setMargins(dp(2), 0, dp(2), 0)
        }
        sectionTabs.addView(appUsageSectionTab, sectionTabParams)
        sectionTabs.addView(screenHistorySectionTab, LinearLayout.LayoutParams(sectionTabParams))
        root.addView(sectionTabs.withTop(12))

        appUsageSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        appUsageSection.addView(infoHeader("App usage ranking",
            "Apps are ranked by foreground time, session count and last-used time for the selected period. System apps appear when Android exposes their usage events. The focused-window detector is preferred when enabled; Android UsageEvents is the fallback, and multi-window behavior can vary by firmware. Battery mAh values are foreground-attributed fuel-gauge estimates. On-battery time counts only the app foreground overlap inside valid discharge-estimation intervals; average mA uses that duration, not total app usage. Total app usage and Screen Time continue to include charging periods. Older battery records do not have reconstructable on-battery time. Unattributed screen-on time is time not assigned to a recorded app session. Unattributed battery mAh and Joules are the estimated whole-device discharge/energy not assigned to recorded app usage over matched sampling coverage. Joules are calculated from sampled battery current and voltage; average Watts use the same on-battery time as mAh.", 16, COLOR_TEXT, true).withTop(14))
        usageRankingRangeLabel = text("App ranking follows the selected period above.", 10, COLOR_MUTED, false)
        appUsageSection.addView(usageRankingRangeLabel.withTop(5))
        appRankingSortButton = Button(this).apply {
            isAllCaps = false
            text = "Sort by battery mAh"
            setOnClickListener {
                when {
                    !sortAppsByBattery && !sortAppsByEnergy -> { sortAppsByBattery = true; sortAppsByEnergy = false }
                    sortAppsByBattery -> { sortAppsByBattery = false; sortAppsByEnergy = true }
                    else -> { sortAppsByBattery = false; sortAppsByEnergy = false }
                }
                appRankingVisibleLimit = INITIAL_USAGE_LIST_LIMIT
                renderUsageAnalyticsPreservingScroll()
            }
        }
        appUsageSection.addView(appRankingSortButton.withTop(5))
        usageAppsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        appUsageSection.addView(usageAppsContainer.withTop(7))
        // Measurement caveats are available from the App usage ranking info icon.

        screenHistorySection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        screenHistorySection.addView(infoHeader("Screen-on history",
            "Choose a year, month or day to move deeper into the history. Open a day to inspect its hourly timeline.", 16, COLOR_TEXT, true).withTop(14))
        screenHistoryContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        screenHistorySection.addView(screenHistoryContainer.withTop(7))

        root.addView(appUsageSection.withTop(4))
        root.addView(screenHistorySection.withTop(4))
        applyUsageSectionVisibility()
        return scroll
    }

    private fun usageSectionTab(label: String, selected: Boolean): TextView = TextView(this).apply {
        text = label
        textSize = 12f
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(dp(7), dp(8), dp(7), dp(8))
        isClickable = true
        isFocusable = true
        contentDescription = label
        styleUsageSectionTab(this, selected)
    }

    private fun styleUsageSectionTab(tab: TextView, selected: Boolean) {
        tab.isSelected = selected
        tab.setTextColor(if (selected) COLOR_BG else COLOR_MUTED)
        tab.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        tab.background = rounded(
            if (selected) COLOR_ACCENT else Color.TRANSPARENT,
            Color.TRANSPARENT,
            13
        )
    }

    private fun setSelectedUsageSection(section: String) {
        selectedUsageSection = if (section == SECTION_SCREEN_HISTORY) SECTION_SCREEN_HISTORY else SECTION_APP_USAGE
        applyUsageSectionVisibility()
    }

    private fun applyUsageSectionVisibility() {
        if (::appUsageSection.isInitialized) {
            appUsageSection.visibility = if (selectedUsageSection == SECTION_APP_USAGE) View.VISIBLE else View.GONE
        }
        if (::screenHistorySection.isInitialized) {
            screenHistorySection.visibility = if (selectedUsageSection == SECTION_SCREEN_HISTORY) View.VISIBLE else View.GONE
        }
        if (::appUsageSectionTab.isInitialized) {
            styleUsageSectionTab(appUsageSectionTab, selectedUsageSection == SECTION_APP_USAGE)
        }
        if (::screenHistorySectionTab.isInitialized) {
            styleUsageSectionTab(screenHistorySectionTab, selectedUsageSection == SECTION_SCREEN_HISTORY)
        }
    }

    private fun create24HourPage(): ScrollView {
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        val root = pageContent()
        scroll.addView(root)

        root.addView(infoHeader("24-hour phone usage profile",
            "Each row is a local clock hour. The profile averages recorded screen-on time across every calendar day from the earliest available tracking or screen-time record through today. Dates without recorded screen-on intervals remain included as zero recorded time. The timeline below shows the selected day's hourly records.", 17, COLOR_TEXT, true).withTop(8))
        val summary = card().apply { setPadding(dp(14), dp(12), dp(14), dp(12)) }
        summary.addView(text("ANALYSIS PERIOD", 10, COLOR_ACCENT, true))
        hourlyProfileStatus = text("Loading hourly history…", 12, COLOR_TEXT, false).withTop(5) as TextView
        summary.addView(hourlyProfileStatus)
        root.addView(summary.withTop(10))

        root.addView(sectionTitle("Average use by hour").withTop(17))
        hourlyProfileContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(hourlyProfileContainer.withTop(7))
        root.addView(infoHeader("Hourly screen-on timeline",
            "Shows recorded screen-on time for each clock hour. Coverage verification does not restrict which recorded screen-time values are displayed.", 17, COLOR_TEXT, true).withTop(20))
        hourlyTimelineDate = LocalDate.now(ZoneId.systemDefault())
        hourlyTimelineDateButton = Button(this).apply {
            isAllCaps = false
            text = formatHourlyTimelineDate(hourlyTimelineDate)
            setOnClickListener {
                val selected = hourlyTimelineDate
                DatePickerDialog(this@MainActivity, { _, year, month, dayOfMonth ->
                    hourlyTimelineDate = LocalDate.of(year, month + 1, dayOfMonth)
                    hourlyTimelineDateButton.text = formatHourlyTimelineDate(hourlyTimelineDate)
                    refreshHourlyTimeline(hourlyTimelineDate)
                }, selected.year, selected.monthValue - 1, selected.dayOfMonth).apply {
                    datePicker.maxDate = System.currentTimeMillis()
                }.show()
            }
        }
        root.addView(hourlyTimelineDateButton.withTop(5))
        hourlyTimelineStatus = text("Loading hourly timeline…", 11, COLOR_MUTED, false).withTop(4) as TextView
        root.addView(hourlyTimelineStatus)
        hourlyTimelineContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(hourlyTimelineContainer.withTop(7))
        // Coverage semantics and legacy-data limitations are available from the timeline info icon.
        return scroll
    }

    /** Render hourly habits from permanent hourly aggregates and any not-yet-compacted sessions. */
    private fun refresh24HourProfile(force: Boolean = false) {
        if (!::hourlyProfileContainer.isInitialized || !::hourlyProfileStatus.isInitialized || !::usageDb.isInitialized) return
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        if (hourlyTimelineDate.isAfter(today)) hourlyTimelineDate = today
        if (::hourlyTimelineDateButton.isInitialized) hourlyTimelineDateButton.text = formatHourlyTimelineDate(hourlyTimelineDate)
        val renderNow = System.currentTimeMillis()
        if (force || hourlyTimelineLastRenderedDate != hourlyTimelineDate ||
            (hourlyTimelineDate == today && renderNow - hourlyTimelineLastRenderedAt >= HOURLY_TIMELINE_REBUILD_INTERVAL_MS)) {
            refreshHourlyTimeline(hourlyTimelineDate)
        }
        if (!force && hourlyProfileLastRenderedDate == today && renderNow - hourlyProfileLastRenderedAt < 60_000L) return
        hourlyProfileLastRenderedDate = today
        hourlyProfileLastRenderedAt = renderNow
        hourlyProfileContainer.removeAllViews()
        val firstEvidence = listOfNotNull(usageDb.firstUsageCoverageStart(), usageDb.firstRawScreenStart()).minOrNull()
        val startDate = firstEvidence?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: today
        val profile = usageDb.hourlyScreenUsageByLocalHour(startDate, today.plusDays(1L), System.currentTimeMillis())
        // The profile denominator includes every calendar date from the earliest available evidence.
        val calendarDayCount = profile.dayCount.coerceAtLeast(1)

        val endDate = today
        val averageDailyMillis = profile.totalMillis / calendarDayCount.toLong()
        val peakHour = if (profile.totalMillis > 0L) profile.hourMillis.indices.maxByOrNull { profile.hourMillis[it] } ?: -1 else -1
        val peakAverage = if (peakHour >= 0) profile.hourMillis[peakHour] / calendarDayCount.toLong() else 0L
        val peakPercent = if (peakHour >= 0) percentageOf(profile.hourMillis[peakHour], profile.totalMillis) else "0.0"
        val peakDescription = if (peakHour >= 0) "Peak hour: ${hourLabel(peakHour)} · ${formatUsageDuration(peakAverage)} · $peakPercent%" else "No screen-on use recorded in this period"
        val dayLabel = if (calendarDayCount == 1) "calendar day" else "calendar days"
        hourlyProfileStatus.text = "Live profile · $calendarDayCount $dayLabel · ${startDate.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault()))} – ${endDate.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault()))}\n" +
            "Average screen-on time: ${formatUsageDuration(averageDailyMillis)}\n" + peakDescription

        val maxPercent = profile.hourMillis.maxOrNull()?.coerceAtLeast(1L) ?: 1L
        profile.hourMillis.forEachIndexed { hour, totalMillis ->
            val averageMillis = totalMillis / calendarDayCount.toLong()
            val percent = if (profile.totalMillis > 0L) totalMillis.toDouble() * 100.0 / profile.totalMillis.toDouble() else 0.0
            val percentText = String.format(Locale.getDefault(), "%.1f%%", percent)
            val item = card().apply { setPadding(dp(11), dp(9), dp(11), dp(9)) }
            val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val labelColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            labelColumn.addView(text("Hour ${hour + 1}", 12, COLOR_TEXT, true))
            labelColumn.addView(text(hourLabel(hour), 10, COLOR_MUTED, false).withTop(1))
            top.addView(labelColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val amount = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
            amount.addView(text(formatUsageDuration(averageMillis), 12, COLOR_ACCENT_DARK, true))
            amount.addView(text(percentText, 10, COLOR_MUTED, false).withTop(1))
            top.addView(amount)
            item.addView(top)
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = ((totalMillis.toDouble() / maxPercent.toDouble()) * 1000.0).roundToInt().coerceIn(0, 1000)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) progressTintList = android.content.res.ColorStateList.valueOf(if (hour == peakHour && totalMillis > 0L) COLOR_GREEN else COLOR_ACCENT)
            }
            item.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply { topMargin = dp(7) })
            if (hour == peakHour && totalMillis > 0L) item.addView(text("Your most-used hour", 9, COLOR_GREEN, true).withTop(4))
            hourlyProfileContainer.addView(item.withBottom(6))
        }
    }

    private fun refreshHourlyTimeline(date: LocalDate) {
        if (!::hourlyTimelineContainer.isInitialized || !::hourlyTimelineStatus.isInitialized || !::usageDb.isInitialized) return
        timelineScreenLineViews.clear()
        hourlyTimelineContainer.removeAllViews()
        val rows = try { usageDb.hourlyActivityForDate(date) } catch (e: Exception) {
            hourlyTimelineStatus.text = "Hourly data unavailable · ${e.message ?: "database error"}"
            return
        }
        hourlyTimelineLastRenderedDate = date
        hourlyTimelineLastRenderedAt = System.currentTimeMillis()
        val recordedHours = rows.count { it.screenMillis > 0L }
        val notStartedHours = rows.count { it.status == "FUTURE" }
        hourlyTimelineStatus.text = "$recordedHours hours with recorded screen-on time · $notStartedHours not started"
        val legacy = try { usageDb.legacyDailySummaryForDate(date) } catch (_: Exception) { null }
        if (legacy != null && (legacy.appUsageMillis > 0L || legacy.screenMillis > 0L || legacy.batteryMah > 0.0)) {
            val legacyCard = card().apply { setPadding(dp(12), dp(10), dp(12), dp(10)) }
            legacyCard.addView(text("Legacy daily summary", 11, COLOR_ACCENT, true))
            legacyCard.addView(text(
                "App usage: ${formatUsageDuration(legacy.appUsageMillis)} · Screen on: ${formatUsageDuration(legacy.screenMillis)} · Battery: ${String.format(Locale.getDefault(), "%.2f mAh", legacy.batteryMah)}. Legacy totals are daily-only; per-app hourly details below are recovered from Android events where available.",
                10, COLOR_MUTED, false
            ).withTop(3))
            hourlyTimelineContainer.addView(legacyCard.withBottom(6))
        }
        val legacyApps = try { usageDb.legacyAppUsageForDate(date) } catch (_: Exception) { emptyList() }
        val legacyAppPackages = legacyApps.map { it.packageName }.toSet()
        if (legacyApps.isNotEmpty()) {
            val legacyAppsCard = card().apply { setPadding(dp(12), dp(10), dp(12), dp(10)) }
            legacyAppsCard.addView(text("Daily app records", 11, COLOR_ACCENT, true))
            legacyApps.forEach { app ->
                legacyAppsCard.addView(text(
                    "${applicationLabel(app.packageName)}: ${formatUsageDuration(app.millis)} · ${app.launches} launches",
                    10, COLOR_TEXT, false
                ).withTop(3))
            }
            legacyAppsCard.addView(text(
                "Hourly values below use timestamped Android events where available. If Android no longer retains those events, the daily total is shown without inventing an hourly split.",
                9, COLOR_MUTED, false
            ).withTop(5))
            hourlyTimelineContainer.addView(legacyAppsCard.withBottom(6))
        }
        val zone = ZoneId.systemDefault()
        val formatter = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
        rows.forEach { entry ->
            val start = java.time.Instant.ofEpochMilli(entry.hourStart).atZone(zone)
            val end = start.plusHours(1L)
            // During a fall-back transition, two different local hours can both be 01:00.
            // Include the UTC offset only for ambiguous clock times so those rows stay distinct.
            fun clockLabel(value: java.time.ZonedDateTime): String {
                val ambiguous = zone.rules.getValidOffsets(value.toLocalDateTime()).size > 1
                return value.format(formatter) + if (ambiguous) " ${value.offset}" else ""
            }
            val label = "${clockLabel(start)}–${clockLabel(end)}"
            val item = card().apply { setPadding(dp(12), dp(10), dp(12), dp(10)) }
            item.addView(text(label, 12, COLOR_TEXT, true))
            val screenLine = hourlyTimelineScreenLine(entry)
            val screenLineView = text(screenLine, 10, COLOR_MUTED, false) as TextView
            timelineScreenLineViews[entry.hourStart] = screenLineView
            item.addView(screenLineView.withTop(2))
            val detail = when {
                entry.screenMillis > 0L -> "Screen-on time from available records"
                entry.status == "FUTURE" -> "This hour has not started"
                else -> "No screen-on time recorded"
            }
            item.addView(text(detail, 10, if (entry.screenMillis > 0L) COLOR_ACCENT_DARK else COLOR_MUTED, true).withTop(3))
            val batteryCoverage = if (entry.batteryCoverageMillis > 0L) {
                "${formatUsageDuration(entry.batteryCoverageMillis)} of ${formatUsageDuration(entry.expectedCoverageMillis)}"
            } else "no confirmed coverage"
            item.addView(text("Battery coverage: ${entry.batteryStatus.lowercase(Locale.getDefault())} · $batteryCoverage", 9, COLOR_MUTED, false).withTop(2))
            if (entry.permissionStatus != "GRANTED") item.addView(text("Permission missing", 9, COLOR_MUTED, false).withTop(2))
            if (entry.apps.isNotEmpty()) {
                entry.apps.forEach { app ->
                    // Always render the recorded app total; coverage status is not a filter.
                    val usage = when {
                        entry.status == "FUTURE" -> "not started"
                        app.usageMillis > 0L -> formatUsageDuration(app.usageMillis)
                        app.packageName in legacyAppPackages -> "hourly detail unavailable"
                        else -> formatUsageDuration(0L)
                    }
                    val battery = if (app.consumedMah > 0.0) String.format(Locale.getDefault(), "%.2f mAh", app.consumedMah) else "mAh unavailable"
                    val attributionTime = if (app.batteryAttributionMillis > 0L) {
                        "on battery ${formatUsageDuration(app.batteryAttributionMillis)}"
                    } else if (app.consumedMah > 0.0) {
                        "on-battery time unavailable for older data"
                    } else null
                    val attributionSuffix = attributionTime?.let { " · $it" }.orEmpty()
                    item.addView(text("${applicationLabel(app.packageName)}: $usage · $battery$attributionSuffix", 10, COLOR_TEXT, false).withTop(2))
                }
            }
            if (entry.usageGapCount > 0 || entry.batteryGapCount > 0) {
                val gapSummary = buildList {
                    if (entry.usageGapCount > 0) add("Usage gaps ${entry.usageGapCount}")
                    if (entry.batteryGapCount > 0) add("Battery gaps ${entry.batteryGapCount}")
                }.joinToString(" · ")
                item.addView(text(gapSummary, 9, COLOR_MUTED, false).withTop(2))
            }
            hourlyTimelineContainer.addView(item.withBottom(5))
        }
    }

    /**
     * Refresh only the duration values in the selected live day's timeline. The timeline
     * contains a row for each local clock hour, so rebuilding all cards every second would
     * cause needless layout work and could disturb the user's scroll position.
     */
    private fun refreshLiveTimelineHours() {
        if (!::usageDb.isInitialized || !::hourlyTimelineContainer.isInitialized || timelineScreenLineViews.isEmpty()) return
        val now = System.currentTimeMillis()
        val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
        // Historical dates are immutable from the live screen's point of view.
        if (hourlyTimelineDate != today) return

        val rows = try {
            usageDb.hourlyActivityForDate(today, now)
        } catch (_: Exception) {
            return
        }
        rows.forEach { entry ->
            val line = timelineScreenLineViews[entry.hourStart] ?: return@forEach
            line.text = hourlyTimelineScreenLine(entry)
        }
    }

    private fun hourlyTimelineScreenLine(entry: UsageAnalyticsDb.HourlyActivity): String =
        if (entry.status == "FUTURE") "Screen-on duration: not started"
        else "Recorded screen-on time: ${formatUsageDuration(entry.screenMillis)}"

    private fun hourLabel(hour: Int): String = String.format(Locale.getDefault(), "%02d:00–%02d:00", hour, hour + 1)

    private fun formatHourlyTimelineDate(date: LocalDate): String =
        date.format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.getDefault()))

    private fun createBatteryPage(): ScrollView {
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        val root = pageContent()
        scroll.addView(root)

        root.addView(infoHeader("Battery insights",
            "Review estimated whole-device discharge and app-attributed battery use across calendar periods. These are separate measurements: app-attributed mAh is not the phone's complete battery consumption.", 18, COLOR_TEXT, true).withTop(8))

        batterySubTabBar = horizontalRow().apply {
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = rounded(COLOR_SURFACE, COLOR_BORDER, 18)
        }
        val statsTab = TextView(this).apply {
            text = "mAh Statistics"; gravity = Gravity.CENTER; textSize = 12f; setPadding(dp(10), dp(11), dp(10), dp(11))
            isClickable = true; isFocusable = true; setOnClickListener { selectBatterySection("STATS") }
        }
        val healthTab = TextView(this).apply {
            text = "Battery Health"; gravity = Gravity.CENTER; textSize = 12f; setPadding(dp(10), dp(11), dp(10), dp(11))
            isClickable = true; isFocusable = true; setOnClickListener { selectBatterySection("HEALTH") }
        }
        statsTab.tag = "STATS"; healthTab.tag = "HEALTH"
        batterySubTabBar.addView(statsTab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        batterySubTabBar.addView(healthTab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(batterySubTabBar.withTop(10))
        batteryHealthContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        batteryStatsContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(batteryHealthContent)
        root.addView(batteryStatsContent)

        val liveCard = card().apply { setPadding(dp(14), dp(14), dp(14), dp(14)) }
        liveCard.addView(infoHeader("Live battery",
            "Remaining charge and current come from Android battery readings. Session discharge uses changes in remaining charge; the full-capacity estimate is calculated separately from multiple readings.", 16, COLOR_TEXT, true))

        batteryLiveStatusView = statusPill("Reading battery…", COLOR_ACCENT_DARK)
        batteryLiveLevelView = text("—%", 25, COLOR_TEXT, true).apply { gravity = Gravity.END }
        val stateRow = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        stateRow.addView(batteryLiveStatusView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val levelColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        levelColumn.addView(text("BATTERY LEVEL", 9, COLOR_MUTED, true))
        levelColumn.addView(batteryLiveLevelView.withTop(2))
        stateRow.addView(levelColumn)
        liveCard.addView(stateRow)

        batteryLiveProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                progressTintList = android.content.res.ColorStateList.valueOf(COLOR_ACCENT)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(COLOR_BORDER)
            }
        }
        liveCard.addView(batteryLiveProgress.withTop(7))

        val remainingCard = card().apply { setPadding(dp(12), dp(11), dp(12), dp(11)) }
        remainingCard.addView(text("Remaining charge · Android reading", 11, COLOR_MUTED, true))
        batteryLiveRemainingView = text("— mAh", 25, COLOR_TEXT, true).withTop(4) as TextView
        remainingCard.addView(batteryLiveRemainingView)
        liveCard.addView(remainingCard.withTop(12))

        val currentCard = card().apply { setPadding(dp(12), dp(10), dp(12), dp(10)) }
        currentCard.addView(text("Live current", 11, COLOR_MUTED, true))
        batteryLiveCurrentView = text("Checking current sensor…", 12, COLOR_TEXT, false).withTop(4) as TextView
        currentCard.addView(batteryLiveCurrentView)
        liveCard.addView(currentCard.withTop(8))

        val screenMetricsRow = horizontalRow().apply { gravity = Gravity.TOP }
        val onScreenCard = card().apply { setPadding(dp(11), dp(11), dp(11), dp(11)) }
        onScreenCard.addView(text("Screen on", 12, COLOR_TEXT, true))
        batteryLiveOnScreenView = text("Duration: —\nDischarge: — mAh", 11, COLOR_MUTED, false).withTop(6) as TextView
        onScreenCard.addView(batteryLiveOnScreenView)
        val offScreenCard = card().apply { setPadding(dp(11), dp(11), dp(11), dp(11)) }
        offScreenCard.addView(text("Screen off", 12, COLOR_TEXT, true))
        batteryLiveOffScreenView = text("Duration: —\nDischarge: — mAh", 11, COLOR_MUTED, false).withTop(6) as TextView
        offScreenCard.addView(batteryLiveOffScreenView)
        screenMetricsRow.addView(onScreenCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) })
        screenMetricsRow.addView(offScreenCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) })
        liveCard.addView(screenMetricsRow.withTop(9))

        val sessionCard = card().apply { setPadding(dp(12), dp(11), dp(12), dp(11)) }
        sessionCard.addView(text("Current session", 12, COLOR_TEXT, true))
        batteryLiveChargeAddedView = text("Session discharge / charge\n— mAh", 18, COLOR_TEXT, true).withTop(5) as TextView
        batteryLiveSessionView = text("Waiting for battery state…", 11, COLOR_MUTED, false).withTop(5) as TextView
        sessionCard.addView(batteryLiveChargeAddedView)
        sessionCard.addView(batteryLiveSessionView)
        liveCard.addView(sessionCard.withTop(9))

        val estimateCard = card().apply { setPadding(dp(12), dp(11), dp(12), dp(11)) }
        estimateCard.addView(text("Battery capacity estimate", 12, COLOR_TEXT, true))
        batteryLiveEstimateView = text("Collecting multiple readings…", 11, COLOR_MUTED, false).withTop(5) as TextView
        estimateCard.addView(batteryLiveEstimateView)
        liveCard.addView(estimateCard.withTop(9))

        val deviceDetailsCard = card().apply { setPadding(dp(12), dp(10), dp(12), dp(10)) }
        batteryLiveTemperatureView = text("Temperature: —", 11, COLOR_TEXT, false)
        batteryLiveElectricalView = text("Voltage: —", 11, COLOR_MUTED, false).withTop(5) as TextView
        deviceDetailsCard.addView(batteryLiveTemperatureView)
        deviceDetailsCard.addView(batteryLiveElectricalView)
        liveCard.addView(deviceDetailsCard.withTop(9))
        batteryHealthContent.addView(liveCard.withTop(12))

        val historyCard = card().apply { setPadding(dp(14), dp(13), dp(14), dp(14)) }
        historyCard.addView(infoHeader("Session History",
            "The five latest completed charging and discharging sessions appear here. See More opens the full history with date/type filters and 100-session pages.", 15, COLOR_TEXT, true))
        batteryHealthHistoryView = text(BatteryHealth.historyText(this), 10, COLOR_MUTED, false).withTop(7) as TextView
        historyCard.addView(batteryHealthHistoryView)
        historyCard.addView(Button(this).apply {
            text = "See More"; isAllCaps = false
            setOnClickListener { startActivity(Intent(this@MainActivity, BatterySessionHistoryActivity::class.java)) }
        }.withTop(8))
        batteryHealthContent.addView(historyCard.withTop(12))

        val healthControlsCard = card().apply { setPadding(dp(14), dp(13), dp(14), dp(14)) }
        healthControlsCard.addView(infoHeader("Battery Health Estimation",
            "Charging Health keeps its existing first-threshold/session-total estimator. remaining Estimated health uses the same robust multi-point regression on completed charging and discharging sessions; only quality-checked samples meeting your selected percentage-point threshold enter its shared 60-day median.", 16, COLOR_TEXT, true))
        val healthActions = horizontalRow()
        healthActions.addView(Button(this).apply {
            text = "Set design capacity"; isAllCaps = false
            setOnClickListener {
                val input = EditText(this@MainActivity).apply {
                    inputType = android.text.InputType.TYPE_CLASS_NUMBER
                    setText(BatteryHealth.designCapacity(this@MainActivity).takeIf { it > 0 }?.toString().orEmpty())
                    hint = "e.g. 5000"
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Battery design capacity (mAh)")
                    .setMessage("Enter the manufacturer's rated capacity. Leave blank until you know the correct value.")
                    .setView(input)
                    .setPositiveButton("Save") { _, _ ->
                        val capacity = input.text.toString().toIntOrNull()
                        if (capacity != null && capacity in 1000..15000) {
                            BatteryHealth.setDesignCapacity(this@MainActivity, capacity)
                            Toast.makeText(this@MainActivity, "Design capacity saved", Toast.LENGTH_SHORT).show()
                            requestBatteryHealthSummaryCalculation(force = true)
                        } else {
                            Toast.makeText(this@MainActivity, "Enter a capacity from 1000 to 15000 mAh", Toast.LENGTH_LONG).show()
                        }
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        })
        healthActions.addView(Button(this).apply {
            text = "Set threshold"; isAllCaps = false
            setOnClickListener {
                val input = EditText(this@MainActivity).apply {
                    inputType = android.text.InputType.TYPE_CLASS_NUMBER
                    setText(BatteryHealth.threshold(this@MainActivity).toString())
                    hint = "Percentage points (40–80)"
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Verified-session threshold")
                    .setMessage("Minimum absolute battery percentage-point change required for a sample. The minimum is 40 pp; maximum is 80 pp. Default: 40 pp.")
                    .setView(input)
                    .setPositiveButton("Save") { _, _ ->
                        val value = input.text.toString().toIntOrNull()
                        if (value != null && value in BatteryHealth.MIN_THRESHOLD..BatteryHealth.MAX_THRESHOLD) {
                            BatteryHealth.setThreshold(this@MainActivity, value)
                            Toast.makeText(this@MainActivity, "Threshold saved. Tap Calculate Health to apply it.", Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(this@MainActivity, "Threshold must be 40–80 percentage points", Toast.LENGTH_LONG).show()
                        }
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        })
        healthControlsCard.addView(healthActions.withTop(7))
        batteryHealthCalculateButton = Button(this).apply {
            text = "Calculate Health"
            isAllCaps = false
            setOnClickListener { requestBatteryHealthSummaryCalculation(force = true) }
        }
        healthControlsCard.addView(batteryHealthCalculateButton.withTop(8))
        batteryHealthContent.addView(healthControlsCard.withTop(12))

        val chargingDashboard = createHealthDashboardCard("Charging Health")
        chargingHealthDashboard = chargingDashboard.second
        batteryHealthContent.addView(chargingDashboard.first.withTop(10))

        val remainingEstimatedDashboard = createHealthDashboardCard("remaining Estimated health")
        remainingEstimatedHealthDashboard = remainingEstimatedDashboard.second
        batteryHealthContent.addView(remainingEstimatedDashboard.first.withTop(10))

        val combinedDashboard = createHealthDashboardCard("Combined Health")
        combinedHealthDashboard = combinedDashboard.second
        batteryHealthContent.addView(combinedDashboard.first.withTop(10))
        refreshBatteryHealthLiveCard()

        val periodScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
        }
        val periodRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        listOf("Today", "Week", "Month", "Year", "Lifetime", "Custom").forEach { period ->
            val chip = TextView(this).apply {
                text = period
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(dp(13), dp(9), dp(13), dp(9))
                isClickable = true
                isFocusable = true
                contentDescription = "Battery period $period"
                setOnClickListener { selectBatteryPeriod(period) }
            }
            batteryPeriodTabs[period] = chip
            periodRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply {
                marginEnd = dp(6)
            })
        }
        periodScroll.addView(periodRow)
        batteryStatsContent.addView(periodScroll.withTop(12))

        batteryRangeLabel = text("Today", 11, COLOR_MUTED, false).withTop(7) as TextView
        batteryStatsContent.addView(batteryRangeLabel)

        val summaryCard = card().apply { setPadding(dp(14), dp(13), dp(14), dp(14)) }
        summaryCard.addView(text("BATTERY CONSUMPTION SUMMARY", 10, COLOR_MUTED, true))
        val firstStats = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        batteryAppAttributedValue = addStat(firstStats, "Reconciled app-attributed")
        batteryDeviceValue = addStat(firstStats, "On-screen Attribution Discharge")
        summaryCard.addView(firstStats.withTop(8))
        val secondStats = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        batteryUnallocatedValue = addStat(secondStats, "Unallocated device discharge")
        batteryLegacyValue = addStat(secondStats, "Legacy/unmatched app estimates")
        summaryCard.addView(secondStats.withTop(8))
        val thirdStats = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        batteryAverageDailyValue = addStat(thirdStats, "Device avg/day")
        batteryAttributionTimeValue = addStat(thirdStats, "On-battery time")
        summaryCard.addView(thirdStats.withTop(8))
        val fourthStats = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        batteryAdjustedValue = addStat(fourthStats, "Historical over-allocation adjusted")
        batterySampleCountValue = addStat(fourthStats, "Device samples")
        summaryCard.addView(fourthStats.withTop(8))
        val remainingStats = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        batteryRemainingOnValue = addStat(remainingStats, "On-screen whole-device discharge")
        batteryRemainingOffValue = addStat(remainingStats, "Off-screen whole-device discharge")
        summaryCard.addView(remainingStats.withTop(8))
        val remainingTotalRow = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        batteryRemainingTotalValue = addStat(remainingTotalRow, "Whole-device discharge (remaining mAh)")
        summaryCard.addView(remainingTotalRow.withTop(8))
        summaryCard.addView(text(
            "App allocations are reconciled against whole-device discharge in matching local-hour buckets. Unallocated discharge is the measured device use not assigned to foreground apps. Legacy/unmatched estimates are preserved separately when no device sample exists for the same hour; historical source records are never rewritten.",
            10, COLOR_MUTED, false
        ).withTop(9))
        batteryStatsContent.addView(summaryCard.withTop(12))

        val energySummaryCard = card().apply { setPadding(dp(14), dp(13), dp(14), dp(14)) }
        energySummaryCard.addView(text("ENERGY CONSUMPTION SUMMARY", 10, COLOR_MUTED, true))
        val energyRow1 = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        batteryEnergyAppAttributedValue = addStat(energyRow1, "Reconciled app energy")
        batteryEnergyDeviceValue = addStat(energyRow1, "On-screen Energy")
        energySummaryCard.addView(energyRow1.withTop(8))
        val energyRow2 = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        batteryEnergyUnallocatedValue = addStat(energyRow2, "Unallocated energy")
        batteryEnergyLegacyValue = addStat(energyRow2, "Legacy/unmatched energy")
        energySummaryCard.addView(energyRow2.withTop(8))
        val energyRow3 = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        batteryEnergyAverageDailyValue = addStat(energyRow3, "Device energy avg/day")
        batteryEnergyAveragePowerValue = addStat(energyRow3, "Average app power")
        energySummaryCard.addView(energyRow3.withTop(8))
        val energyRow4 = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        batteryEnergyAdjustedValue = addStat(energyRow4, "Energy over-allocation adjusted")
        batteryEnergySamplesValue = addStat(energyRow4, "Valid energy samples")
        energySummaryCard.addView(energyRow4.withTop(8))
        energySummaryCard.addView(text(
            "Energy values are stored as Joules and displayed in J/kJ/MJ. Average app power is app-attributed energy divided by the existing matched on-battery time. Older mAh-only history has no reconstructable energy and remains unavailable.",
            10, COLOR_MUTED, false
        ).withTop(9))
        batteryStatsContent.addView(energySummaryCard.withTop(8))

        val drillCard = card().apply { setPadding(dp(14), dp(13), dp(14), dp(14)) }
        drillCard.addView(infoHeader("Battery history · tap to explore",
            "Long ranges are grouped by year, then month, day and hour. Only the current level is rendered to keep the screen responsive.", 14, COLOR_TEXT, true))
        batteryDrillContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        drillCard.addView(batteryDrillContainer.withTop(8))
        batteryStatsContent.addView(drillCard.withTop(12))

        val trendCard = card().apply { setPadding(dp(14), dp(13), dp(14), dp(14)) }
        trendCard.addView(infoHeader("Battery usage trend",
            "Bars compare reconciled app allocations with whole-device discharge over matching local-hour coverage. Legacy/unmatched hours are excluded from these bars and shown separately above.", 15, COLOR_TEXT, true))
        trendCard.addView(text("RECONCILED APP-ATTRIBUTED", 9, COLOR_ACCENT_DARK, true).withTop(7))
        trendCard.addView(text("WHOLE-DEVICE ESTIMATE", 9, COLOR_MUTED, true).withTop(2))
        batteryTrendContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        trendCard.addView(batteryTrendContainer.withTop(9))
        batteryStatsContent.addView(trendCard.withTop(12))

        val appsCard = card().apply { setPadding(dp(14), dp(13), dp(14), dp(14)) }
        appsCard.addView(infoHeader("Top battery-consuming apps",
            "Apps are ranked using only mAh reconciled to recorded whole-device discharge in the same local-hour buckets. Historical estimates without matching device samples remain preserved separately and are excluded from this ranking.", 15, COLOR_TEXT, true))
        batteryTopAppsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        appsCard.addView(batteryTopAppsContainer.withTop(8))
        batteryStatsContent.addView(appsCard.withTop(12))

        val meterCard = card().apply { setPadding(dp(14), dp(13), dp(14), dp(14)) }
        meterCard.addView(infoHeader("Floating mAh Meter",
            "Enable the optional third floating-timer mode. Mode 3 shows normalized screen-on time, app-attributed battery, average power use, and normalized remaining time. The remaining-time prediction uses whole-device screen-on energy measured since Mode 3 activation, with a two-minute and two-sample minimum; its energy window resets at local midnight. Single taps switch display modes; a three-second hold activates or deactivates Mode 3. Activating it captures fresh baselines.", 15, COLOR_TEXT, true))
        floatingTimerMahMeterButton = Button(this).apply {
            isAllCaps = false
            setOnClickListener { toggleFloatingTimerMahMeter() }
        }
        meterCard.addView(floatingTimerMahMeterButton.withTop(8))
        batteryMeterStatusText = text("The mAh Meter is off.", 11, COLOR_MUTED, false).withTop(4) as TextView
        meterCard.addView(batteryMeterStatusText)
        batteryStatsContent.addView(meterCard.withTop(12))

        styleBatteryPeriodTabs()
        styleBatterySubTabs()
        renderBatteryDrilldown(emptyList(), LocalDate.now(), LocalDate.now())
        return scroll
    }

    private fun selectBatterySection(section: String) {
        selectedBatterySection = section
        styleBatterySubTabs()
        startBatteryHealthSecondRefreshIfVisible(forceSummaryRefresh = section == "HEALTH")
    }

    private fun startBatteryHealthSecondRefreshIfVisible(forceSummaryRefresh: Boolean = false) {
        uiHandler.removeCallbacks(batteryHealthSecondRefresh)
        if (activityResumed && currentPage == PAGE_BATTERY && selectedBatterySection == "HEALTH") {
            refreshBatteryHealthLiveCard(forceSummaryRefresh = forceSummaryRefresh)
            uiHandler.postDelayed(batteryHealthSecondRefresh, ONE_SECOND_MS)
        }
    }

    private fun refreshBatteryHealthLiveCard(forceSummaryRefresh: Boolean = false) {
        if (!::batteryLiveStatusView.isInitialized) return
        val state = BatteryHealth.liveState(this)
        if (state == null) {
            batteryLiveStatusView.text = "Status unavailable"
            styleStatusPill(batteryLiveStatusView, COLOR_AMBER)
            batteryLiveLevelView.text = "—%"
            batteryLiveRemainingView.text = "Unavailable"
            batteryLiveCurrentView.text = "Android did not provide a current reading."
            batteryLiveOnScreenView.text = "Duration: —\nDischarge / power: unavailable"
            batteryLiveOffScreenView.text = "Duration: —\nDischarge / power: unavailable"
            return
        }
        batteryLiveStatusView.text = when {
            state.status == "Charging" -> "Charging · ${state.source}"
            state.status == "Full" -> "Full · ${state.source} connected"
            state.plugged -> "${state.status} · ${state.source}"
            else -> "${state.status} · On battery"
        }
        styleStatusPill(batteryLiveStatusView, when {
            state.status == "Charging" || state.status == "Full" -> COLOR_GREEN
            state.plugged -> COLOR_AMBER
            else -> COLOR_ACCENT_DARK
        })
        batteryLiveLevelView.text = "${state.level}%"
        batteryLiveProgress.progress = state.level
        batteryLiveRemainingView.text = state.chargeCounterMah?.let {
            "${formatBatteryMah(it)} mAh"
        } ?: "Unavailable from Android"
        batteryLiveCurrentView.text = state.currentMa?.let { rawCurrent ->
            val magnitude = formatBatteryCurrent(rawCurrent)
            val rawSign = if (rawCurrent >= 0.0) "+" else "−"
            val source = state.currentSource?.let { " ($it)" }.orEmpty()
            when {
                state.plugged && state.status == "Charging" -> "Charging current: +$magnitude mA$source\nRaw sensor: $rawSign$magnitude mA"
                !state.plugged -> "Discharge current: −$magnitude mA$source\nRaw sensor: $rawSign$magnitude mA"
                else -> "Current while externally powered: $magnitude mA$source\nRaw sensor: $rawSign$magnitude mA"
            }
        } ?: "Current reading unavailable or near zero"

        fun powerRange(min: Double?, avg: Double?, max: Double?): String {
            if (min == null || avg == null || max == null) return "Min / avg / max: — / — / — W"
            return "Min / avg / max: ${String.format(Locale.getDefault(), "%.2f", min)} / ${String.format(Locale.getDefault(), "%.2f", avg)} / ${String.format(Locale.getDefault(), "%.2f", max)} W"
        }
        val onDuration = BatteryHealth.formatSessionDuration(state.sessionScreenOnMillis)
        val offDuration = BatteryHealth.formatSessionDuration(state.sessionScreenOffMillis)
        if (state.sessionKind == "CHARGE") {
            batteryLiveOnScreenView.text = "Duration: $onDuration\n${powerRange(state.sessionScreenOnPowerMinW, state.sessionScreenOnPowerAvgW, state.sessionScreenOnPowerMaxW)}"
            batteryLiveOffScreenView.text = "Duration: $offDuration\n${powerRange(state.sessionScreenOffPowerMinW, state.sessionScreenOffPowerAvgW, state.sessionScreenOffPowerMaxW)}"
        } else if (state.sessionKind == "DISCHARGE") {
            batteryLiveOnScreenView.text = "Duration: $onDuration\nDischarge: ${state.sessionScreenOnDischargeMah?.let { formatBatteryMah(it) } ?: "—"} mAh"
            batteryLiveOffScreenView.text = "Duration: $offDuration\nDischarge: ${state.sessionScreenOffDischargeMah?.let { formatBatteryMah(it) } ?: "—"} mAh"
        } else {
            batteryLiveOnScreenView.text = "Duration: $onDuration\nNo active session"
            batteryLiveOffScreenView.text = "Duration: $offDuration\nNo active session"
        }

        batteryLiveChargeAddedView.text = when {
            state.sessionKind == "CHARGE" && state.sessionMah != null -> "Charged this session\n+${formatBatteryMah(state.sessionMah)} mAh"
            state.sessionKind == "DISCHARGE" && state.sessionMah != null -> "Session discharge\n${formatBatteryMah(state.sessionMah)} mAh"
            state.sessionKind == "CHARGE" -> "Charging session\nWaiting for valid remaining-charge readings"
            state.sessionKind == "DISCHARGE" -> "Discharging session\nWaiting for valid remaining-charge readings"
            else -> "Session usage\nCollecting a baseline"
        }
        val elapsed = state.sessionElapsedMillis?.let { BatteryHealth.formatSessionDuration(it) } ?: "—"
        val start = state.sessionStartLevel?.let { "started at $it%" } ?: "start level unavailable"
        val change = state.sessionChangePercent?.let {
            when { it > 0 -> "+$it"; it < 0 -> "−${kotlin.math.abs(it)}"; else -> "0" }
        } ?: "—"
        batteryLiveSessionView.text = if (state.sessionKind != null) {
            "${if (state.sessionKind == "CHARGE") "Charging" else "Discharging"} · $elapsed · $start · change $change percentage points" +
                (state.sessionStartRemainingMah?.let { "\nStarting remaining charge: ${formatBatteryMah(it)} mAh" } ?: "")
        } else "Collecting a session baseline"

        val designCapacity = BatteryHealth.designCapacity(this)
        batteryLiveEstimateView.text = if (state.sessionKind == "DISCHARGE") {
            val capacity = state.liveCapacityMah?.takeIf { state.liveCapacityQualityAccepted }
            val estimateBody = when {
                capacity != null -> {
                    val health = if (designCapacity > 0) "\nEstimated health: ${String.format(Locale.getDefault(), "%.1f", capacity * 100.0 / designCapacity)}%" else "\nSet design capacity to calculate health percentage"
                    "Estimated full capacity: ${formatBatteryMah(capacity)} mAh$health"
                }
                state.liveCapacityPointCount >= 5 && state.liveCapacitySocSpan >= 20 -> "Readings inconsistent · capacity estimate withheld until the fit improves"
                else -> "Collecting data · ${state.liveCapacityPointCount}/5 distinct levels · ${state.liveCapacitySocSpan}/20 percentage points"
            }
            "$estimateBody\nCoverage: ${state.liveCapacitySocSpan} pp · Points: ${state.liveCapacityPointCount}" +
                (state.liveCapacityFitMadMah?.let { " · Median fit residual: ${formatBatteryMah(it)} mAh" } ?: "") +
                (if (capacity != null) "\nLive estimate is provisional until the session reaches the configured ${BatteryHealth.threshold(this)} pp verification threshold." else "")
        } else {
            val capturedMah = state.sessionThresholdMah
            val capturedProgress = state.sessionThresholdPercent ?: 0
            val liveCapacity = if (state.sessionKind == "CHARGE" && capturedProgress > 0 && capturedMah != null && capturedMah > 0.0)
                capturedMah * 100.0 / capturedProgress else null
            val liveHealth = if (liveCapacity != null && designCapacity > 0) liveCapacity * 100.0 / designCapacity else null
            when {
                state.sessionKind == "CHARGE" && liveCapacity != null && liveHealth != null ->
                    "Charging capacity estimate\n${liveCapacity.toInt()} mAh · ${String.format(Locale.getDefault(), "%.1f", liveHealth)}% health · first threshold reading at +$capturedProgress pp"
                state.sessionKind == "CHARGE" && liveCapacity != null ->
                    "Charging capacity estimate\n${liveCapacity.toInt()} mAh · first threshold reading at +$capturedProgress pp · set design capacity for health %"
                state.sessionKind == "CHARGE" -> "Charging capacity estimate\nWaiting for the first valid threshold reading"
                else -> "Full-capacity estimate\nAvailable during an active charging or discharging session"
            }
        }
        batteryLiveTemperatureView.text = state.temperatureC?.let { "Temperature: ${String.format(Locale.getDefault(), "%.1f", it)} °C" }
            ?: "Temperature unavailable from Android"
        batteryLiveElectricalView.text = buildString {
            append("Voltage: ")
            append(state.voltageV?.let { "${String.format(Locale.getDefault(), "%.3f", it)} V" } ?: "unavailable")
            state.cycleCount?.let { append(" · Battery cycles: $it") }
            if (state.voltageV != null && state.currentMa != null) {
                val batteryPowerW = state.voltageV * kotlin.math.abs(state.currentMa) / 1000.0
                append(" · Battery-side power: ${String.format(Locale.getDefault(), "%.2f", batteryPowerW)} W")
            }
        }
        if (::chargingHealthDashboard.isInitialized) {
            requestBatteryHealthSummaryCalculation(force = forceSummaryRefresh)
        }
    }

    private fun createHealthDashboardCard(title: String): Pair<View, HealthDashboardViews> {
        val dashboardCard = card().apply { setPadding(dp(14), dp(13), dp(14), dp(14)) }
        dashboardCard.addView(text(title, 15, COLOR_TEXT, true))
        val value = text("—", 24, COLOR_TEXT, true).withTop(6) as TextView
        val indicator = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(COLOR_ACCENT)
        }.withTop(7) as ProgressBar
        val capacity = text("Estimated capacity: unavailable", 12, COLOR_MUTED, false).withTop(7) as TextView
        val details = text("No eligible sessions calculated yet", 11, COLOR_MUTED, false).withTop(4) as TextView
        dashboardCard.addView(value)
        dashboardCard.addView(indicator)
        dashboardCard.addView(capacity)
        dashboardCard.addView(details)
        return dashboardCard to HealthDashboardViews(value, indicator, capacity, details)
    }

    private fun updateHealthDashboard(
        views: HealthDashboardViews,
        estimate: BatteryHealth.DirectionEstimate?,
        designCapacity: Int,
        extraDetails: String? = null
    ) {
        val capacityMah = estimate?.estimateMah
        if (capacityMah == null) {
            views.value.text = "—"
            views.indicator.progress = 0
            views.indicator.visibility = View.GONE
            views.capacity.text = "Estimated capacity: unavailable"
            views.details.text = extraDetails ?: "No eligible verified sessions in the last 60 days"
            return
        }
        val healthPercent = if (designCapacity > 0) capacityMah * 100.0 / designCapacity else null
        views.value.text = healthPercent?.let {
            "${String.format(Locale.getDefault(), "%.1f", it)}%"
        } ?: "${capacityMah.toInt()} mAh"
        views.indicator.visibility = if (healthPercent != null) View.VISIBLE else View.GONE
        views.indicator.progress = healthPercent?.toInt()?.coerceIn(0, 100) ?: 0
        views.capacity.text = "Estimated capacity: ${capacityMah.toInt()} mAh" +
            if (designCapacity > 0) " · Design: $designCapacity mAh" else " · Set design capacity to show health %"
        val counts = estimate.estimateSampleCount
        val methods = "${estimate.primarySampleCount} first-threshold · ${estimate.fallbackSampleCount} fallback"
        views.details.text = extraDetails ?: "$counts eligible samples (60 days) · $methods"
    }

    private fun renderBatteryHealthDashboards(summary: BatteryHealth.Summary) {
        dashboardRemainingEstimatedHealthCapacityMah = summary.remainingEstimatedHealth.estimateMah
        dashboardRemainingEstimatedHealthReadAt = System.currentTimeMillis()
        val designCapacity = BatteryHealth.designCapacity(this)
        updateHealthDashboard(chargingHealthDashboard, summary.charging, designCapacity)
        val remainingDetails = "${summary.remainingEstimatedHealth.estimateSampleCount} verified multi-point samples (60 days) · " +
            "${summary.remainingEstimatedChargeSampleCount} charging + ${summary.remainingEstimatedDischargeSampleCount} discharging"
        updateHealthDashboard(remainingEstimatedHealthDashboard, summary.remainingEstimatedHealth, designCapacity, remainingDetails)
        val combinedDetails = if (summary.combinedEstimateMah != null) {
            "Charging: ${summary.charging.estimateSampleCount} samples · Discharging: ${summary.discharging.estimateSampleCount} samples · " +
                "First-threshold: ${summary.charging.primarySampleCount + summary.discharging.primarySampleCount} · " +
                "Fallback: ${summary.charging.fallbackSampleCount + summary.discharging.fallbackSampleCount}"
        } else {
            "Combined estimate requires eligible charging and discharging estimates"
        }
        val combined = summary.combinedEstimateMah?.let {
            BatteryHealth.DirectionEstimate(
                estimateMah = it,
                verifiedCount = summary.charging.verifiedCount + summary.discharging.verifiedCount,
                estimateSampleCount = summary.charging.estimateSampleCount + summary.discharging.estimateSampleCount,
                primarySampleCount = summary.charging.primarySampleCount + summary.discharging.primarySampleCount,
                fallbackSampleCount = summary.charging.fallbackSampleCount + summary.discharging.fallbackSampleCount
            )
        }
        updateHealthDashboard(combinedHealthDashboard, combined, designCapacity, combinedDetails)
    }

    /** Runs the 60-day database calculation off the UI thread; normal refresh remains 30 seconds. */
    private fun requestBatteryHealthSummaryCalculation(force: Boolean = false) {
        val requestAt = System.currentTimeMillis()
        if (!force && requestAt - batteryHealthSummaryLastRefreshAt < BATTERY_HEALTH_SUMMARY_REFRESH_MS) return
        if (!batteryHealthCalculationQueued.compareAndSet(false, true)) {
            if (force) batteryHealthCalculationPending.set(true)
            return
        }
        if (::batteryHealthCalculateButton.isInitialized) {
            batteryHealthCalculateButton.isEnabled = false
            batteryHealthCalculateButton.text = "Calculating…"
        }
        try {
            batteryHealthCalculationExecutor.execute {
                val result = runCatching {
                    val summary = BatteryHealth.summary(applicationContext)
                    val history = BatteryHealth.historyText(applicationContext)
                    summary to history
                }
                uiHandler.post {
                    batteryHealthCalculationQueued.set(false)
                    if (!isFinishing && !isDestroyed) {
                        result.onSuccess { (summary, history) ->
                            if (::chargingHealthDashboard.isInitialized && ::remainingEstimatedHealthDashboard.isInitialized && ::combinedHealthDashboard.isInitialized) {
                                renderBatteryHealthDashboards(summary)
                                if (::batteryHealthHistoryView.isInitialized) batteryHealthHistoryView.text = history
                            }
                            batteryHealthSummaryLastRefreshAt = System.currentTimeMillis()
                        }.onFailure { error ->
                            if (force) Toast.makeText(this, "Battery health calculation failed: ${error.message ?: "database error"}", Toast.LENGTH_LONG).show()
                        }
                        if (::batteryHealthCalculateButton.isInitialized) {
                            batteryHealthCalculateButton.isEnabled = true
                            batteryHealthCalculateButton.text = "Calculate Health"
                        }
                    }
                    if (batteryHealthCalculationPending.getAndSet(false) && !isFinishing && !isDestroyed) {
                        requestBatteryHealthSummaryCalculation(force = true)
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            batteryHealthCalculationQueued.set(false)
            if (::batteryHealthCalculateButton.isInitialized) {
                batteryHealthCalculateButton.isEnabled = true
                batteryHealthCalculateButton.text = "Calculate Health"
            }
        }
    }

    private fun formatBatteryCurrent(valueMa: Double): String = String.format(Locale.getDefault(), "%.0f", kotlin.math.abs(valueMa))

    private fun styleBatterySubTabs() {
        if (!::batteryHealthContent.isInitialized || !::batteryStatsContent.isInitialized) return
        batteryStatsContent.visibility = if (selectedBatterySection == "STATS") View.VISIBLE else View.GONE
        batteryHealthContent.visibility = if (selectedBatterySection == "HEALTH") View.VISIBLE else View.GONE
        if (::batterySubTabBar.isInitialized) {
            for (i in 0 until batterySubTabBar.childCount) {
                val tab = batterySubTabBar.getChildAt(i) as? TextView ?: continue
                val selected = tab.tag == selectedBatterySection
                tab.setTextColor(if (selected) COLOR_BG else COLOR_MUTED)
                tab.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                tab.background = rounded(if (selected) COLOR_ACCENT else Color.TRANSPARENT, Color.TRANSPARENT, 14)
            }
        }
    }

    private fun selectBatteryPeriod(period: String) {
        if (period == "Custom") {
            openBatteryCustomRange()
        } else {
            selectedBatteryPeriod = period
            batteryDrillYear = null; batteryDrillMonth = null; batteryDrillDate = null
            styleBatteryPeriodTabs()
            refreshBatteryPage()
        }
    }

    private fun styleBatteryPeriodTabs() {
        batteryPeriodTabs.forEach { (period, chip) ->
            val selected = period == selectedBatteryPeriod
            chip.setTextColor(if (selected) COLOR_BG else COLOR_MUTED)
            chip.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            chip.background = rounded(if (selected) COLOR_ACCENT else COLOR_SURFACE, if (selected) Color.TRANSPARENT else COLOR_BORDER, 18)
        }
    }

    private fun openBatteryCustomRange() {
        val today = LocalDate.now()
        val start = customBatteryStartDate ?: today.withDayOfMonth(1)
        DatePickerDialog(this, { _, year, month, day ->
            val selectedStart = LocalDate.of(year, month + 1, day)
            customBatteryStartDate = selectedStart
            val end = customBatteryEndDate?.takeIf { !it.isBefore(selectedStart) } ?: today.coerceAtLeast(selectedStart)
            DatePickerDialog(this, { _, endYear, endMonth, endDay ->
                val selectedEnd = LocalDate.of(endYear, endMonth + 1, endDay)
                customBatteryEndDate = selectedEnd.coerceAtLeast(selectedStart)
                selectedBatteryPeriod = "Custom"
                batteryDrillYear = null; batteryDrillMonth = null; batteryDrillDate = null
                styleBatteryPeriodTabs()
                refreshBatteryPage()
            }, end.year, end.monthValue - 1, end.dayOfMonth).apply {
                setTitle("Choose end date")
                datePicker.minDate = selectedStart.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                datePicker.maxDate = System.currentTimeMillis()
            }.show()
        }, start.year, start.monthValue - 1, start.dayOfMonth).apply {
            setTitle("Choose start date")
            datePicker.maxDate = System.currentTimeMillis()
        }.show()
    }

    private fun batterySelectedDates(): Pair<LocalDate, LocalDate> {
        val today = LocalDate.now()
        return when (selectedBatteryPeriod) {
            "Week" -> today.with(TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)) to today
            "Month" -> today.withDayOfMonth(1) to today
            "Year" -> today.withDayOfYear(1) to today
            "Lifetime" -> LocalDate.of(1970, 1, 1) to today
            "Custom" -> (customBatteryStartDate ?: today) to (customBatteryEndDate ?: today)
            else -> today to today
        }
    }

    private fun refreshBatteryControls() {
        if (::floatingTimerMahMeterButton.isInitialized) {
            val meterEnabled = FloatingTimerPrefs.isMahMeterEnabled(this)
            val meterActive = FloatingTimerPrefs.isMahMeterActive(this)
            floatingTimerMahMeterButton.text = if (meterEnabled) "mAh Meter: ON" else "mAh Meter: OFF"
            if (::batteryMeterStatusText.isInitialized) {
                batteryMeterStatusText.text = when {
                    !meterEnabled -> "Off · Enable this to make the third floating-timer mode available."
                    meterActive -> "Mode 3 is active. Hold the floating timer for 3 seconds to deactivate it."
                    else -> "Enabled but inactive. Hold the floating timer for 3 seconds to activate Mode 3."
                }
            }
        }
        if (::floatingTimerDischargeSessionMeterButton.isInitialized) {
            val enabled = FloatingTimerPrefs.isDischargeSessionMeterEnabled(this)
            floatingTimerDischargeSessionMeterButton.text =
                if (enabled) "Discharge Session Meter: ON" else "Discharge Session Meter: OFF"
            if (::batteryDischargeSessionMeterStatusText.isInitialized) {
                batteryDischargeSessionMeterStatusText.text = if (enabled) {
                    "On · Mode 4 is available in the floating-timer tap cycle. It reads the active discharging session only."
                } else {
                    "Off · Enable this to add optional Mode 4 to the floating-timer tap cycle."
                }
            }
        }
    }

    private fun refreshBatteryCollectionControls() {
        if (!::batteryTrackingButton.isInitialized) return
        val enabled = BatteryTrackingPrefs.isEnabled(this)
        batteryTrackingButton.text = if (enabled) "Disable battery data collection" else "Enable battery data collection"
        batteryTrackingStatusText.text = if (enabled) compactBatteryStatus(BatteryStatsCollector.permissionStatus(this)) else "Off · Battery-current samples and app-attributed estimates are not being collected"
    }

    private fun refreshBatteryPage() {
        if (!::batteryTrendContainer.isInitialized || !::batteryTopAppsContainer.isInitialized) return
        refreshBatteryControls()
        if (currentPage != PAGE_BATTERY) return
        try {
            if (BatteryTrackingPrefs.isEnabled(this)) BatteryStatsCollector.sampleAsync(this)
            val now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            val (startDate, endDate) = batterySelectedDates()
            val start = startDate.atStartOfDay(zone).toInstant().toEpochMilli()
            val end = endDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val dayCount = (ChronoUnit.DAYS.between(startDate, endDate) + 1L).coerceAtLeast(1L)
            val periodLabel = if (startDate == endDate) startDate.format(DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.getDefault()))
                else "${startDate.format(DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.getDefault()))} – ${endDate.format(DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.getDefault()))}"
            batteryRangeLabel.text = "$selectedBatteryPeriod · $periodLabel"

            val battery = usageDb.batteryReconciliationBetween(start, end, now)
            val dayTotals = battery.dailyTotals
            val averageDays = if (selectedBatteryPeriod == "Lifetime") {
                dayTotals.firstOrNull()?.let { (ChronoUnit.DAYS.between(it.date, endDate) + 1L).coerceAtLeast(1L) } ?: dayCount
            } else dayCount
            val averageDevice = if (averageDays > 0) battery.deviceDischargeMah / averageDays.toDouble() else 0.0
            batteryAppAttributedValue.text = "${formatBatteryMah(battery.appAttributedMah)} mAh"
            batteryDeviceValue.text = "${formatBatteryMah(battery.deviceDischargeMah)} mAh"
            batteryUnallocatedValue.text = "${formatBatteryMah(battery.unallocatedDeviceMah)} mAh"
            batteryLegacyValue.text = "${formatBatteryMah(battery.unmatchedLegacyAppMah)} mAh"
            batteryAverageDailyValue.text = "${formatBatteryMah(averageDevice)} mAh"
            batteryAttributionTimeValue.text = formatUsageDuration(battery.appAttributionMillis)
            batteryAdjustedValue.text = "${formatBatteryMah(battery.adjustedOverAttributionMah)} mAh"
            batterySampleCountValue.text = battery.deviceSampleCount.toString()
            val remainingTotals = usageDb.readableDatabase.rawQuery(
                "SELECT COALESCE(SUM(on_screen_mah),0),COALESCE(SUM(off_screen_mah),0),COALESCE(SUM(whole_device_mah),0) FROM hourly_remaining_discharge WHERE hour_start>=? AND hour_start<?",
                arrayOf(start.toString(), end.toString())
            ).use { c -> if (c.moveToFirst()) Triple(c.getDouble(0), c.getDouble(1), c.getDouble(2)) else Triple(0.0,0.0,0.0) }
            batteryRemainingOnValue.text = "${formatBatteryMah(remainingTotals.first)} mAh"
            batteryRemainingOffValue.text = "${formatBatteryMah(remainingTotals.second)} mAh"
            batteryRemainingTotalValue.text = "${formatBatteryMah(remainingTotals.third)} mAh"
            val energyCoverageSuffix = if (battery.deviceEnergySampleCount > 0 && battery.deviceEnergySampleCount < battery.deviceSampleCount) " · partial" else ""
            batteryEnergyAppAttributedValue.text = if (battery.deviceEnergySampleCount > 0) formatBatteryEnergy(battery.appAttributedJoules) + energyCoverageSuffix else "Unavailable"
            batteryEnergyDeviceValue.text = if (battery.deviceEnergySampleCount > 0) formatBatteryEnergy(battery.deviceDischargeJoules) + energyCoverageSuffix else "Unavailable"
            batteryEnergyUnallocatedValue.text = if (battery.deviceEnergySampleCount > 0) formatBatteryEnergy(battery.unallocatedDeviceJoules) + energyCoverageSuffix else "Unavailable"
            batteryEnergyLegacyValue.text = when {
                battery.unmatchedLegacyAppJoules > 0.0 -> formatBatteryEnergy(battery.unmatchedLegacyAppJoules)
                battery.unmatchedLegacyAppMah > 0.0001 -> "Unavailable · legacy mAh-only"
                else -> "0 J"
            }
            batteryEnergyAverageDailyValue.text = if (battery.deviceEnergySampleCount > 0) formatBatteryEnergy(battery.deviceDischargeJoules / averageDays.toDouble()) + "/day" + energyCoverageSuffix else "Unavailable"
            val averageAppPower = if (battery.appEnergySampleCount > 0 && battery.appEnergySampleCount >= battery.appAttributionSampleCount)
                formatBatteryAveragePower(battery.appAttributedJoules, battery.appEnergyAttributionMillis) else null
            batteryEnergyAveragePowerValue.text = averageAppPower ?: if (battery.deviceEnergySampleCount > 0) "Partial / unavailable" else "Unavailable"
            batteryEnergyAdjustedValue.text = if (battery.deviceEnergySampleCount > 0) formatBatteryEnergy(battery.adjustedOverAttributionJoules) else "Unavailable"
            batteryEnergySamplesValue.text = "${battery.deviceEnergySampleCount} / ${battery.deviceSampleCount}"

            renderBatteryDrilldown(dayTotals, startDate, endDate)
            renderBatteryTrend(dayTotals, startDate, endDate)
            renderBatteryTopApps(battery.apps)
            styleBatterySubTabs()
            refreshBatteryControls()
        } catch (e: Exception) {
            batteryRangeLabel.text = "Battery history could not be read: ${e.message ?: "database error"}"
            batteryTrendContainer.removeAllViews()
            batteryTopAppsContainer.removeAllViews()
            batteryTrendContainer.addView(text("No chart available until battery history can be read.", 11, COLOR_MUTED, false))
        }
    }

    private fun renderBatteryDrilldown(
        dayTotals: List<UsageAnalyticsDb.BatteryDayTotal>,
        startDate: LocalDate,
        endDate: LocalDate
    ) {
        if (!::batteryDrillContainer.isInitialized) return
        batteryDrillContainer.removeAllViews()
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val first = startDate
        val last = endDate
        val totalDays = (ChronoUnit.DAYS.between(first, last) + 1L).coerceAtLeast(1L)
        val rootLevel = when {
            selectedBatteryPeriod == "Today" || totalDays == 1L -> "HOURS"
            first.year != last.year || totalDays > 366L -> "YEARS"
            YearMonth.from(first) != YearMonth.from(last) -> "MONTHS"
            else -> "DAYS"
        }
        fun row(
            label: String, app: Double, device: Double, click: (() -> Unit)? = null,
            appJoules: Double = 0.0, deviceJoules: Double = 0.0
        ) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(7), dp(10), dp(4), dp(10))
                if (click != null) { isClickable = true; isFocusable = true; setOnClickListener { click() } }
            }
            item.addView(text(label, 12, COLOR_TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val values = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
            values.addView(text("${formatBatteryMah(device)} mAh device", 10, COLOR_ACCENT_DARK, true))
            values.addView(text("${formatBatteryMah(app)} mAh apps", 9, COLOR_MUTED, false).withTop(2))
            if (deviceJoules > 0.0 || appJoules > 0.0) {
                values.addView(text("${formatBatteryEnergy(deviceJoules)} device · ${formatBatteryEnergy(appJoules)} apps", 9, COLOR_ACCENT_DARK, false).withTop(2))
            }
            item.addView(values)
            batteryDrillContainer.addView(item)
            batteryDrillContainer.addView(View(this).apply { setBackgroundColor(COLOR_BORDER) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        }
        fun totals(from: LocalDate, toExclusive: LocalDate): Pair<Double, Double> {
            val a = dayTotals.filter { !it.date.isBefore(from) && it.date.isBefore(toExclusive) }
            return a.sumOf { it.appAttributedMah } to a.sumOf { it.deviceDischargeMah }
        }
        fun energyTotals(from: LocalDate, toExclusive: LocalDate): Pair<Double, Double> {
            val a = dayTotals.filter { !it.date.isBefore(from) && it.date.isBefore(toExclusive) }
            return a.sumOf { it.appAttributedJoules } to a.sumOf { it.deviceDischargeJoules }
        }
        fun back(label: String, action: () -> Unit) {
            batteryDrillContainer.addView(text("‹  $label", 11, COLOR_ACCENT_DARK, true).apply {
                setPadding(0, dp(5), dp(8), dp(9)); isClickable = true; setOnClickListener { action() }
            })
        }
        when {
            batteryDrillDate != null -> {
                val date = batteryDrillDate!!
                back("Back to days") { batteryDrillDate = null; renderBatteryDrilldown(dayTotals, startDate, endDate) }
                batteryDrillContainer.addView(text(date.format(DateTimeFormatter.ofPattern("EEEE, dd MMM yyyy", Locale.getDefault())), 12, COLOR_TEXT, true))
                for (hour in 0..23) {
                    val hStart = date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
                    val hEnd = date.atTime(hour, 0).plusHours(1).atZone(zone).toInstant().toEpochMilli()
                    val b = usageDb.batteryReconciliationBetween(hStart, minOf(hEnd, now + 1L), now)
                    row(hourLabel(hour), b.appAttributedMah, b.deviceDischargeMah,
                        appJoules = b.appAttributedJoules, deviceJoules = b.deviceDischargeJoules)
                }
            }
            batteryDrillMonth != null -> {
                val month = batteryDrillMonth!!
                back(if (batteryDrillYear != null) "Back to months" else "Back to overview") {
                    batteryDrillMonth = null; renderBatteryDrilldown(dayTotals, startDate, endDate)
                }
                val from = maxOf(month.atDay(1), first); val to = minOf(month.plusMonths(1).atDay(1), last.plusDays(1))
                var d = to.minusDays(1)
                while (!d.isBefore(from)) {
                    val date = d
                    val v = totals(date, date.plusDays(1))
                    val e = energyTotals(date, date.plusDays(1))
                    row(date.format(DateTimeFormatter.ofPattern("EEE, dd MMM", Locale.getDefault())), v.first, v.second,
                        click = { batteryDrillDate = date; renderBatteryDrilldown(dayTotals, startDate, endDate) },
                        appJoules = e.first, deviceJoules = e.second)
                    d = d.minusDays(1)
                }
            }
            batteryDrillYear != null -> {
                val year = batteryDrillYear!!
                back("Back to years") { batteryDrillYear = null; renderBatteryDrilldown(dayTotals, startDate, endDate) }
                var m = YearMonth.of(year, 12)
                val minMonth = YearMonth.from(maxOf(first, LocalDate.of(year, 1, 1)))
                val maxMonth = YearMonth.from(minOf(last, LocalDate.of(year, 12, 31)))
                m = maxMonth
                while (!m.isBefore(minMonth)) {
                    val month = m; val v = totals(maxOf(month.atDay(1), first), minOf(month.plusMonths(1).atDay(1), last.plusDays(1)))
                    val e = energyTotals(maxOf(month.atDay(1), first), minOf(month.plusMonths(1).atDay(1), last.plusDays(1)))
                    row(month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())), v.first, v.second,
                        click = { batteryDrillMonth = month; renderBatteryDrilldown(dayTotals, startDate, endDate) },
                        appJoules = e.first, deviceJoules = e.second)
                    m = m.minusMonths(1)
                }
            }
            rootLevel == "HOURS" -> {
                batteryDrillContainer.addView(text("Hourly discharge for ${first.format(DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.getDefault()))}", 12, COLOR_TEXT, true))
                for (hour in 0..23) {
                    val hStart = first.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
                    val hEnd = first.atTime(hour, 0).plusHours(1).atZone(zone).toInstant().toEpochMilli()
                    val b = usageDb.batteryReconciliationBetween(hStart, minOf(hEnd, now + 1L), now)
                    row(hourLabel(hour), b.appAttributedMah, b.deviceDischargeMah,
                        appJoules = b.appAttributedJoules, deviceJoules = b.deviceDischargeJoules)
                }
            }
            rootLevel == "YEARS" -> {
                for (year in last.year downTo first.year) {
                    val from = maxOf(first, LocalDate.of(year, 1, 1)); val to = minOf(last.plusDays(1), LocalDate.of(year + 1, 1, 1))
                    val v = totals(from, to)
                    val e = energyTotals(from, to)
                    row(year.toString(), v.first, v.second,
                        click = { batteryDrillYear = year; renderBatteryDrilldown(dayTotals, startDate, endDate) },
                        appJoules = e.first, deviceJoules = e.second)
                }
            }
            rootLevel == "MONTHS" -> {
                var m = YearMonth.from(last); val minMonth = YearMonth.from(first)
                while (!m.isBefore(minMonth)) {
                    val month = m; val v = totals(maxOf(month.atDay(1), first), minOf(month.plusMonths(1).atDay(1), last.plusDays(1)))
                    val e = energyTotals(maxOf(month.atDay(1), first), minOf(month.plusMonths(1).atDay(1), last.plusDays(1)))
                    row(month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())), v.first, v.second,
                        click = { batteryDrillMonth = month; renderBatteryDrilldown(dayTotals, startDate, endDate) },
                        appJoules = e.first, deviceJoules = e.second)
                    m = m.minusMonths(1)
                }
            }
            else -> {
                var d = last
                while (!d.isBefore(first)) {
                    val date = d; val v = totals(date, date.plusDays(1))
                    val e = energyTotals(date, date.plusDays(1))
                    row(date.format(DateTimeFormatter.ofPattern("EEE, dd MMM", Locale.getDefault())), v.first, v.second,
                        click = { batteryDrillDate = date; renderBatteryDrilldown(dayTotals, startDate, endDate) },
                        appJoules = e.first, deviceJoules = e.second)
                    d = d.minusDays(1)
                }
            }
        }
        if (batteryDrillContainer.childCount == 0) batteryDrillContainer.addView(text("No battery history is available for this range yet.", 11, COLOR_MUTED, false))
    }

    private data class BatteryTrendBucket(val label: String, val appMah: Double, val deviceMah: Double)

    private fun renderBatteryTrend(
        dayTotals: List<UsageAnalyticsDb.BatteryDayTotal>,
        startDate: LocalDate,
        endDate: LocalDate
    ) {
        batteryTrendContainer.removeAllViews()
        if (dayTotals.isEmpty()) {
            batteryTrendContainer.addView(text(
                if (BatteryTrackingPrefs.isEnabled(this)) "Waiting for recorded discharge samples in this period." else "Enable battery estimates below to begin collecting battery history.",
                11, COLOR_MUTED, false
            ))
            return
        }
        val spanDays = (ChronoUnit.DAYS.between(startDate, endDate) + 1L).coerceAtLeast(1L)
        val grouped = linkedMapOf<String, Pair<Double, Double>>()
        fun addBucket(key: String, app: Double, device: Double) {
            val old = grouped[key] ?: (0.0 to 0.0)
            grouped[key] = (old.first + app) to (old.second + device)
        }
        when {
            selectedBatteryPeriod == "Year" || (selectedBatteryPeriod == "Lifetime" && spanDays > 750L) || (selectedBatteryPeriod == "Custom" && spanDays > 750L) -> {
                dayTotals.forEach { item -> addBucket(item.date.year.toString(), item.appAttributedMah, item.deviceDischargeMah) }
            }
            spanDays > 45L -> {
                dayTotals.forEach { item -> addBucket(YearMonth.from(item.date).format(DateTimeFormatter.ofPattern("MMM yy", Locale.getDefault())), item.appAttributedMah, item.deviceDischargeMah) }
            }
            else -> {
                val values = dayTotals.associateBy { it.date }
                var date = startDate
                while (!date.isAfter(endDate)) {
                    val item = values[date]
                    addBucket(date.format(DateTimeFormatter.ofPattern("dd MMM", Locale.getDefault())), item?.appAttributedMah ?: 0.0, item?.deviceDischargeMah ?: 0.0)
                    date = date.plusDays(1)
                }
            }
        }
        val maxValue = grouped.values.maxOfOrNull { maxOf(it.first, it.second) }?.coerceAtLeast(0.001) ?: 0.001
        grouped.forEach { (label, values) ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val heading = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
            heading.addView(text(label, 10, COLOR_TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            heading.addView(text("${formatBatteryMah(values.second)} mAh device", 9, COLOR_MUTED, false))
            row.addView(heading)
            val energyApps = when {
                selectedBatteryPeriod == "Year" || (selectedBatteryPeriod == "Lifetime" && spanDays > 750L) || (selectedBatteryPeriod == "Custom" && spanDays > 750L) -> dayTotals.filter { it.date.year.toString() == label }.sumOf { it.appAttributedJoules }
                spanDays > 45L -> dayTotals.filter { YearMonth.from(it.date).format(DateTimeFormatter.ofPattern("MMM yy", Locale.getDefault())) == label }.sumOf { it.appAttributedJoules }
                else -> dayTotals.firstOrNull { it.date.format(DateTimeFormatter.ofPattern("dd MMM", Locale.getDefault())) == label }?.appAttributedJoules ?: 0.0
            }
            val energyDevice = when {
                selectedBatteryPeriod == "Year" || (selectedBatteryPeriod == "Lifetime" && spanDays > 750L) || (selectedBatteryPeriod == "Custom" && spanDays > 750L) -> dayTotals.filter { it.date.year.toString() == label }.sumOf { it.deviceDischargeJoules }
                spanDays > 45L -> dayTotals.filter { YearMonth.from(it.date).format(DateTimeFormatter.ofPattern("MMM yy", Locale.getDefault())) == label }.sumOf { it.deviceDischargeJoules }
                else -> dayTotals.firstOrNull { it.date.format(DateTimeFormatter.ofPattern("dd MMM", Locale.getDefault())) == label }?.deviceDischargeJoules ?: 0.0
            }
            if (energyDevice > 0.0) row.addView(text("${formatBatteryEnergy(energyApps)} apps · ${formatBatteryEnergy(energyDevice)} device", 9, COLOR_ACCENT_DARK, false).withTop(2))
            val appBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = ((values.first / maxValue) * 1000.0).roundToInt().coerceIn(0, 1000)
                progressTintList = android.content.res.ColorStateList.valueOf(COLOR_ACCENT)
                minimumHeight = dp(6)
            }
            row.addView(appBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(3) })
            val deviceBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = ((values.second / maxValue) * 1000.0).roundToInt().coerceIn(0, 1000)
                progressTintList = android.content.res.ColorStateList.valueOf(COLOR_MUTED)
                minimumHeight = dp(6)
            }
            row.addView(deviceBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(2) })
            row.addView(text("App-attributed ${formatBatteryMah(values.first)} mAh", 9, COLOR_ACCENT_DARK, false).withTop(2))
            batteryTrendContainer.addView(row.withTop(8))
        }
    }

    private fun renderBatteryTopApps(appBattery: Map<String, UsageAnalyticsDb.AppBatteryUsage>) {
        batteryTopAppsContainer.removeAllViews()
        val ranked = appBattery.entries.filter { it.value.consumedMah > 0.0001 }
            .sortedByDescending { it.value.consumedMah }.take(8)
        if (ranked.isEmpty()) {
            batteryTopAppsContainer.addView(text(
                if (BatteryTrackingPrefs.isEnabled(this)) "No app-attributed battery records are available for this period yet." else "Turn on per-app battery estimates to build an app-wise battery ranking.",
                11, COLOR_MUTED, false
            ))
            return
        }
        val maxMah = ranked.maxOf { it.value.consumedMah }.coerceAtLeast(0.001)
        ranked.forEachIndexed { index, entry ->
            val packageName = entry.key
            val appName = try {
                val info = packageManager.getApplicationInfo(packageName, 0)
                packageManager.getApplicationLabel(info).toString()
            } catch (_: Exception) { packageName.substringAfterLast('.') }
            val line = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
            line.addView(text("${index + 1}. $appName", 12, COLOR_TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            line.addView(text("${formatBatteryMah(entry.value.consumedMah)} mAh", 11, COLOR_ACCENT_DARK, true))
            batteryTopAppsContainer.addView(line.withTop(if (index == 0) 2 else 9))
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = ((entry.value.consumedMah / maxMah) * 1000.0).roundToInt().coerceIn(0, 1000)
                progressTintList = android.content.res.ColorStateList.valueOf(COLOR_ACCENT)
            }
            batteryTopAppsContainer.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply { topMargin = dp(3) })
            batteryTopAppsContainer.addView(text("On battery ${formatUsageDuration(entry.value.batteryAttributionMillis)} · ${entry.value.sampleCount} samples", 9, COLOR_MUTED, false).withTop(2))
            if (entry.value.energySampleCount > 0 && entry.value.consumedJoules > 0.0) {
                val complete = entry.value.energySampleCount >= entry.value.sampleCount
                val power = if (complete) formatBatteryAveragePower(entry.value.consumedJoules, entry.value.energyAttributionMillis) else null
                batteryTopAppsContainer.addView(text(
                    "${formatBatteryEnergy(entry.value.consumedJoules)} · ${power ?: "average power unavailable"}" + if (complete) "" else " · partial energy",
                    9, COLOR_ACCENT_DARK, true
                ).withTop(2))
            }
        }
    }

    private fun createServicePage(): ScrollView {
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        val root = pageContent()
        scroll.addView(root)

        root.addView(infoHeader("Settings",
            "Configure monitoring, app and screen tracking, floating displays, permissions, and backups.", 17, COLOR_TEXT, true).withTop(8))
        val setupWizardButton = Button(this).apply {
            isAllCaps = false
            text = "Open permission & service setup wizard"
            setOnClickListener { startActivity(Intent(this@MainActivity, PermissionSetupWizardActivity::class.java)) }
        }
        root.addView(setupWizardButton.withTop(9))

        val uiRefreshCard = card().apply { setPadding(dp(15), dp(13), dp(15), dp(13)) }
        uiRefreshCard.addView(infoHeader("Interface auto refresh",
            "When enabled, visible pages update automatically at their normal intervals and after background collection. When disabled, use the floating refresh icon to update the current page. Background tracking and collection continue either way. Live Battery Health remains automatic.", 11, COLOR_MUTED, true))
        val uiAutoRefreshSwitch = Switch(this).apply {
            text = "Enable automatic UI refresh"
            textSize = 13f
            setTextColor(COLOR_TEXT)
            isChecked = UiAutoRefreshPrefs.isEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, enabled ->
                UiAutoRefreshPrefs.setEnabled(this@MainActivity, enabled)
                syncUiAutoRefreshSchedulers()
                if (enabled) refreshCurrentPageData()
                Toast.makeText(
                    this@MainActivity,
                    if (enabled) "Automatic UI refresh enabled" else "Manual UI refresh enabled",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        uiRefreshCard.addView(uiAutoRefreshSwitch.withTop(7))
        root.addView(uiRefreshCard.withTop(10))

        val usbCard = card().apply { setPadding(dp(15), dp(13), dp(15), dp(13)) }
        usbCard.addView(infoHeader("USB & charging monitor",
            "USB monitoring records host-mode peripheral connections and charging sessions separately. Dismissing the app keeps its foreground monitor running; recovery checks help restart it if Android or HyperOS stops it. On Xiaomi/HyperOS, enable Settings > Apps > Background autostart and set Battery saver to No restrictions. Android Force stop cannot be bypassed; open the app again afterward.", 11, COLOR_MUTED, true))
        statusText = text("USB monitoring is off.", 13, COLOR_TEXT, false).withTop(7) as TextView
        usbCard.addView(statusText)
        monitorButton = Button(this).apply {
            isAllCaps = false
            text = "Start USB monitoring"
            setOnClickListener { toggleMonitoring() }
        }
        usbCard.addView(monitorButton.withTop(9))
        autoRecoveryCheckBox = CheckBox(this).apply {
            text = "Auto-recover monitor"
            textSize = 13f
            setTextColor(COLOR_TEXT)
            isChecked = Prefs.isAutoRecoveryEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setAutoRecoveryEnabled(this@MainActivity, checked)
                MonitorRecoveryScheduler.ensureScheduled(this@MainActivity)
                refreshServicePage()
            }
        }
        usbCard.addView(autoRecoveryCheckBox.withTop(5))
        // Recovery limitations are available from the card info icon.
        root.addView(usbCard.withTop(10))

        val usageCard = card().apply { setPadding(dp(15), dp(13), dp(15), dp(13)) }
        usageCard.addView(infoHeader("Screen & app background tracking",
            "The service requests usage updates about once a minute while Android keeps it running. Battery restrictions and Doze can delay checks while the phone sleeps.", 11, COLOR_MUTED, true))
        usageStatusText = text("Background updates are off.", 13, COLOR_TEXT, false).withTop(6) as TextView
        usageCard.addView(usageStatusText)
        usagePermissionButton = Button(this).apply {
            isAllCaps = false
            text = "Grant Usage Access"
            setOnClickListener {
                try { startActivity(usageCollector.usageAccessIntent()) }
                catch (_: Exception) { Toast.makeText(this@MainActivity, "Could not open Usage Access settings", Toast.LENGTH_LONG).show() }
            }
        }
        usageCard.addView(usagePermissionButton.withTop(7))
        usageBackgroundButton = Button(this).apply {
            isAllCaps = false
            text = "Start background updates"
            setOnClickListener { toggleUsageBackgroundTracking() }
        }
        usageCard.addView(usageBackgroundButton.withTop(6))
        // Background scheduling details are available from the card info icon.
        root.addView(usageCard.withTop(10))

        val batterySamplingCard = card().apply { setPadding(dp(15), dp(13), dp(15), dp(14)) }
        batterySamplingCard.addView(infoHeader("Battery data collection",
            "Enable or disable whole-device current sampling and app-attributed battery estimates. Charging intervals are excluded. Sampling runs while Android allows the service to work; Doze and device restrictions may delay readings.", 11, COLOR_MUTED, true))
        batteryTrackingStatusText = text("Battery-current sampling is ready.", 12, COLOR_TEXT, false).withTop(7) as TextView
        batterySamplingCard.addView(batteryTrackingStatusText)
        batteryTrackingButton = Button(this).apply {
            isAllCaps = false
            setOnClickListener { toggleBatteryTracking() }
        }
        batterySamplingCard.addView(batteryTrackingButton.withTop(7))
        val attributionPermissionButton = Button(this).apply {
            isAllCaps = false
            text = "Manage app-attribution permissions"
            setOnClickListener {
                try {
                    if (!usageCollector.hasUsageAccess()) startActivity(usageCollector.usageAccessIntent())
                    else openForegroundAccessibilitySettings()
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "Could not open attribution permissions", Toast.LENGTH_LONG).show()
                }
            }
        }
        batterySamplingCard.addView(attributionPermissionButton.withTop(5))
        batterySamplingCard.addView(infoHeader("Sampling interval",
            "Default: 5 seconds. Supported range: 1–60 seconds. Shorter intervals request readings more often and may increase background work; Android and the fuel-gauge hardware can delay or repeat readings.", 10, COLOR_MUTED, true).withTop(10))
        batteryIntervalInput = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            hint = "Interval in seconds (1–60)"
            setText(BatterySamplingPrefs.seconds(this@MainActivity).toString())
            textSize = 15f
        }
        batterySamplingCard.addView(batteryIntervalInput.withTop(5))
        val saveInterval = Button(this).apply {
            isAllCaps = false
            text = "Save sampling interval"
            setOnClickListener {
                val seconds = batteryIntervalInput.text.toString().trim().toIntOrNull()
                if (seconds == null || seconds !in BatterySamplingPrefs.MIN_SECONDS..BatterySamplingPrefs.MAX_SECONDS) {
                    batteryIntervalInput.error = "Enter a whole number from 1 to 60 seconds"
                    return@setOnClickListener
                }
                val previousSeconds = BatterySamplingPrefs.seconds(this@MainActivity)
                if (seconds == previousSeconds) {
                    Toast.makeText(this@MainActivity, "Sampling interval is already ${seconds}s", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                BatterySamplingPrefs.setSeconds(this@MainActivity, seconds)
                BatteryStatsCollector.resetTrackingBaseline(this@MainActivity)
                if (BatteryTrackingPrefs.isEnabled(this@MainActivity)) {
                    try {
                        UsageTrackingService.start(this@MainActivity)
                        Toast.makeText(this@MainActivity, "Sampling interval set to ${seconds}s. A new baseline has started.", Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity, "Interval saved, but the service could not be restarted: ${e.message ?: "system restriction"}", Toast.LENGTH_LONG).show()
                    }
                } else {
                    Toast.makeText(this@MainActivity, "Sampling interval saved: ${seconds}s. It will apply when battery estimates are enabled.", Toast.LENGTH_LONG).show()
                }
                refreshServicePage()
            }
        }
        batterySamplingCard.addView(saveInterval.withTop(6))
        root.addView(batterySamplingCard.withTop(10))

        val aggregationCard = card().apply { setPadding(dp(15), dp(13), dp(15), dp(13)) }
        aggregationCard.addView(infoHeader("Automatic hourly aggregation",
            "Completed screen and app sessions are aggregated into permanent hourly totals. Raw completed sessions and associated samples are retained for at least 24 hours after the session ends, then become eligible for cleanup after dependent aggregation and attribution have completed. Active sessions and pending one-sample attribution tails are retained. Aggregation is requested after activity changes and also has a 15-minute recovery schedule, which Android may defer. Failed transactions retain raw records for retry. Older daily-only summaries remain archived and are never redistributed into hourly data.", 11, COLOR_ACCENT, true))
        root.addView(aggregationCard.withTop(10))

        val foregroundCard = card().apply { setPadding(dp(15), dp(13), dp(15), dp(13)) }
        foregroundCard.addView(infoHeader("Foreground app detection",
            "Recommended for HyperOS floating windows and multi-window use. The detector follows Accessibility focus events and rechecks the focused app about every 2 seconds while the screen is on. It records package identity and timestamps only; it does not read or save page text. Enable “Prime ON foreground detector” in Android Accessibility settings. You can disable it there at any time.", 11, COLOR_ACCENT, true))
        accessibilityDetectionStatusText = text("Checking Accessibility detector status…", 12, COLOR_TEXT, false).withTop(7) as TextView
        foregroundCard.addView(accessibilityDetectionStatusText)
        accessibilityDetectionButton = Button(this).apply {
            isAllCaps = false
            text = "Open Accessibility settings"
            setOnClickListener { openForegroundAccessibilitySettings() }
        }
        foregroundCard.addView(accessibilityDetectionButton.withTop(7))
        // Detector behavior and privacy details are available from the card info icon.
        root.addView(foregroundCard.withTop(10))

        val floatingCard = card().apply { setPadding(dp(15), dp(13), dp(15), dp(14)) }
        floatingCard.addView(infoHeader("Floating timer",
            "Configure Mode 1 and Mode 2, each with up to four optional information rows. Enable Mode 3 from the Battery tab, and enable optional Mode 4 below. A single tap cycles through the available modes; drag to reposition. The pill stays visible above Prime ON and other apps, and is restored after app-task cleanup when Android permits. Display-over-other-apps and Usage Access permissions are required. For best HyperOS reliability, enable Background autostart and set Battery saver to No restrictions.", 11, COLOR_ACCENT, true))
        floatingTimerToggle = CheckBox(this).apply {
            text = "Enable floating timer"
            setTextColor(COLOR_TEXT)
            textSize = 14f
            setOnCheckedChangeListener { _, checked -> if (!updatingFloatingTimerControl) onFloatingTimerToggleChanged(checked) }
        }
        floatingCard.addView(floatingTimerToggle.withTop(4))
        floatingTimerStatusText = text("Off. The timer stays hidden until enabled.", 11, COLOR_MUTED, false).withTop(2) as TextView
        floatingCard.addView(floatingTimerStatusText)

        floatingCard.addView(infoHeader("Optional Mode 4 · Discharge Session Meter",
            "Enable the fourth floating-timer mode. It shows mAh used, screen-on time, average whole-device battery power, and estimated remaining time for the active discharging session. Average power is integrated from valid consecutive battery-current × voltage samples belonging to that same session; gaps are excluded. Remaining time uses current battery energy divided by that session's average power, and requires at least two minutes plus two valid power intervals. Enabling this option does not create, reset, or alter battery sessions.", 11, COLOR_MUTED, true).withTop(10))
        floatingTimerDischargeSessionMeterButton = Button(this).apply {
            isAllCaps = false
            text = if (FloatingTimerPrefs.isDischargeSessionMeterEnabled(this@MainActivity)) "Discharge Session Meter: ON" else "Discharge Session Meter: OFF"
            setOnClickListener { toggleFloatingTimerDischargeSessionMeter() }
        }
        floatingCard.addView(floatingTimerDischargeSessionMeterButton.withTop(6))
        batteryDischargeSessionMeterStatusText = text(
            if (FloatingTimerPrefs.isDischargeSessionMeterEnabled(this)) "On · Mode 4 is available in the floating-timer tap cycle." else "Off · Enable this to add optional Mode 4 to the floating-timer tap cycle.",
            11, COLOR_MUTED, false
        ).withTop(3) as TextView
        floatingCard.addView(batteryDischargeSessionMeterStatusText)

        updatingFloatingTimerModeControls = true
        floatingCard.addView(text("MODE 1 · ROW 1", 10, COLOR_MUTED, true).withTop(11))
        floatingTimerMode1Row1Spinner = createFloatingTimerInfoSpinner(FloatingTimerPrefs.mode1Row1(this)) { FloatingTimerPrefs.setMode1Row1(this@MainActivity, it) }
        floatingCard.addView(floatingTimerMode1Row1Spinner.withTop(3))
        floatingCard.addView(text("MODE 1 · ROW 2 (OPTIONAL)", 10, COLOR_MUTED, true).withTop(7))
        floatingTimerMode1Row2Spinner = createFloatingTimerInfoSpinner(FloatingTimerPrefs.mode1Row2(this)) { FloatingTimerPrefs.setMode1Row2(this@MainActivity, it) }
        floatingCard.addView(floatingTimerMode1Row2Spinner.withTop(3))
        floatingCard.addView(text("MODE 1 · ROW 3 (OPTIONAL)", 10, COLOR_MUTED, true).withTop(7))
        floatingTimerMode1Row3Spinner = createFloatingTimerInfoSpinner(FloatingTimerPrefs.mode1Row3(this)) { FloatingTimerPrefs.setMode1Row3(this@MainActivity, it) }
        floatingCard.addView(floatingTimerMode1Row3Spinner.withTop(3))
        floatingCard.addView(text("MODE 1 · ROW 4 (OPTIONAL)", 10, COLOR_MUTED, true).withTop(7))
        floatingTimerMode1Row4Spinner = createFloatingTimerInfoSpinner(FloatingTimerPrefs.mode1Row4(this)) { FloatingTimerPrefs.setMode1Row4(this@MainActivity, it) }
        floatingCard.addView(floatingTimerMode1Row4Spinner.withTop(3))

        floatingCard.addView(text("MODE 2 · ROW 1", 10, COLOR_MUTED, true).withTop(12))
        floatingTimerMode2Row1Spinner = createFloatingTimerInfoSpinner(FloatingTimerPrefs.mode2Row1(this)) { FloatingTimerPrefs.setMode2Row1(this@MainActivity, it) }
        floatingCard.addView(floatingTimerMode2Row1Spinner.withTop(3))
        floatingCard.addView(text("MODE 2 · ROW 2 (OPTIONAL)", 10, COLOR_MUTED, true).withTop(7))
        floatingTimerMode2Row2Spinner = createFloatingTimerInfoSpinner(FloatingTimerPrefs.mode2Row2(this)) { FloatingTimerPrefs.setMode2Row2(this@MainActivity, it) }
        floatingCard.addView(floatingTimerMode2Row2Spinner.withTop(3))
        floatingCard.addView(text("MODE 2 · ROW 3 (OPTIONAL)", 10, COLOR_MUTED, true).withTop(7))
        floatingTimerMode2Row3Spinner = createFloatingTimerInfoSpinner(FloatingTimerPrefs.mode2Row3(this)) { FloatingTimerPrefs.setMode2Row3(this@MainActivity, it) }
        floatingCard.addView(floatingTimerMode2Row3Spinner.withTop(3))
        floatingCard.addView(text("MODE 2 · ROW 4 (OPTIONAL)", 10, COLOR_MUTED, true).withTop(7))
        floatingTimerMode2Row4Spinner = createFloatingTimerInfoSpinner(FloatingTimerPrefs.mode2Row4(this)) { FloatingTimerPrefs.setMode2Row4(this@MainActivity, it) }
        floatingCard.addView(floatingTimerMode2Row4Spinner.withTop(3))
        updatingFloatingTimerModeControls = false
        // The legacy two single-metric choices are lazily migrated into each mode's first row.

        floatingCard.addView(text("TIME DISPLAY FORMAT", 10, COLOR_MUTED, true).withTop(12))
        updatingFloatingTimerTimeFormat = true
        floatingTimerTimeFormatSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, listOf(
                "H:M:S · Always show hours, minutes and seconds",
                "H:M / +M:S · Hybrid with + for minutes and seconds"
            )).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            setSelection(if (FloatingTimerPrefs.timeFormat(this@MainActivity) == FloatingTimerPrefs.TIME_FORMAT_HYBRID) 1 else 0, false)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (updatingFloatingTimerTimeFormat) return
                    FloatingTimerPrefs.setTimeFormat(
                        this@MainActivity,
                        if (position == 1) FloatingTimerPrefs.TIME_FORMAT_HYBRID else FloatingTimerPrefs.TIME_FORMAT_HMS
                    )
                }
            }
        }
        floatingCard.addView(floatingTimerTimeFormatSpinner.withTop(3))
        updatingFloatingTimerTimeFormat = false

        floatingCard.addView(text(
            "The mAh Meter can be enabled from the Battery tab. Single taps switch display modes; hold the timer for 3 seconds to activate or deactivate Mode 3.",
            10, COLOR_MUTED, false
        ).withTop(9))

        floatingTimerPermissionButton = Button(this).apply {
            isAllCaps = false
            text = "Allow display over other apps"
            visibility = View.GONE
            setOnClickListener {
                try {
                    if (!Settings.canDrawOverlays(this@MainActivity)) {
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    } else if (!usageCollector.hasUsageAccess()) {
                        startActivity(usageCollector.usageAccessIntent())
                    }
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "Could not open the required permission settings", Toast.LENGTH_LONG).show()
                }
            }
        }
        floatingCard.addView(floatingTimerPermissionButton.withTop(7))

        floatingTimerSizeLabel = text("Timer size · ${FloatingTimerPrefs.sizeSp(this)} sp", 11, COLOR_MUTED, false).withTop(9) as TextView
        floatingCard.addView(floatingTimerSizeLabel)
        val sizeSeek = SeekBar(this).apply {
            max = 17
            progress = (FloatingTimerPrefs.sizeSp(this@MainActivity) - 5).coerceIn(0, 17)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val size = 5 + progress
                    FloatingTimerPrefs.setSizeSp(this@MainActivity, size)
                    floatingTimerSizeLabel.text = "Timer size · $size sp"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        floatingCard.addView(sizeSeek)
        floatingTimerOpacityLabel = text("Opacity · ${FloatingTimerPrefs.opacity(this)}%", 11, COLOR_MUTED, false).withTop(5) as TextView
        floatingCard.addView(floatingTimerOpacityLabel)
        val opacitySeek = SeekBar(this).apply {
            max = 85
            progress = FloatingTimerPrefs.opacity(this@MainActivity) - 15
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val opacity = 15 + progress
                    FloatingTimerPrefs.setOpacity(this@MainActivity, opacity)
                    floatingTimerOpacityLabel.text = "Opacity · $opacity%"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        floatingCard.addView(opacitySeek)
        val timerFillCheck = CheckBox(this).apply {
            text = "Fill floating timer background"
            textSize = 13f
            setTextColor(COLOR_TEXT)
            isChecked = FloatingTimerPrefs.isBackgroundFillEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                FloatingTimerPrefs.setBackgroundFillEnabled(this@MainActivity, checked)
            }
        }
        floatingCard.addView(timerFillCheck.withTop(7))
        addOverlayColorControl(floatingCard, "Timer text color", FloatingTimerPrefs.textColor(this)) { FloatingTimerPrefs.setTextColor(this, it) }
        addOverlayColorControl(floatingCard, "Timer background color", FloatingTimerPrefs.backgroundColor(this)) { FloatingTimerPrefs.setBackgroundColor(this, it) }
        // Timer modes and permission requirements are available from the card info icon.
        root.addView(floatingCard.withTop(10))
        buildFloatingInfoWindowCard(root)

        val backupCard = card().apply { setPadding(dp(15), dp(13), dp(15), dp(14)) }
        backupCard.addView(infoHeader("Backup & restore",
            "A backup includes USB, charging, screen-time, app-session history and saved settings. Save the ZIP outside the app, such as Downloads or cloud storage, so it remains available after uninstalling. Android permissions may need to be granted again after reinstall.", 11, COLOR_ACCENT, true))
        val createBackupButton = Button(this).apply {
            isAllCaps = false
            text = "Create backup"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                    putExtra(Intent.EXTRA_TITLE, "Device-Activity-Tracker-Backup-${java.text.SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())}.zip")
                }
                startActivityForResult(intent, REQUEST_CREATE_BACKUP)
            }
        }
        backupCard.addView(createBackupButton.withTop(8))
        val restoreBackupButton = Button(this).apply {
            isAllCaps = false
            text = "Restore backup"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                }
                startActivityForResult(intent, REQUEST_RESTORE_BACKUP)
            }
        }
        backupCard.addView(restoreBackupButton.withTop(6))
        backupCard.addView(text("Restore replaces current data. Back up first.", 10, COLOR_MUTED, false).withTop(5))
        root.addView(backupCard.withTop(10))
        val clearDataCard = card().apply { setPadding(dp(15), dp(13), dp(15), dp(14)) }
        clearDataCard.addView(infoHeader("Clear tracking history",
            "Clear a selected local-date range, or use the existing seven-tap protection to clear all tracking history. USB peripheral connection/disconnection records, settings, permissions and service configuration are preserved.", 11, COLOR_MUTED, true))
        val clearDateRangeButton = Button(this).apply {
            isAllCaps = false
            text = "Clear Selected Dates"
            setOnClickListener { chooseTrackingHistoryDateRange() }
        }
        clearDataCard.addView(clearDateRangeButton.withTop(8))
        clearUserDataProgressText = text("Full history reset · 0 / 7 taps · Tap the button seven times within 8 seconds to unlock confirmation.", 11, COLOR_TEXT, false).withTop(8) as TextView
        clearDataCard.addView(clearUserDataProgressText)
        clearUserDataTapButton = Button(this).apply {
            isAllCaps = false
            text = "Clear User Data · Tap 7 Times"
            setOnClickListener { onClearUserDataTap() }
        }
        clearDataCard.addView(clearUserDataTapButton.withTop(7))
        root.addView(clearDataCard.withTop(12))
        return scroll
    }

    private fun buildFloatingInfoWindowCard(root: LinearLayout) {
        floatingInfoWindowChecks.clear()
        floatingInfoWindowSliders.clear()
        val infoCard = card().apply { setPadding(dp(15), dp(13), dp(15), dp(14)) }
        infoCard.addView(infoHeader(
            "Floating information window",
            "Shows selected live battery information above other apps. The window is non-touchable: taps pass through to the app underneath. Position and size are controlled here; it does not change battery collection or attribution.",
            11, COLOR_ACCENT, true
        ))
        floatingInfoWindowToggle = CheckBox(this).apply {
            text = "Enable floating information window"
            setTextColor(COLOR_TEXT)
            textSize = 14f
            isChecked = FloatingInfoWindowPrefs.isEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                if (!updatingFloatingInfoWindowControls) onFloatingInfoWindowToggleChanged(checked)
            }
        }
        infoCard.addView(floatingInfoWindowToggle.withTop(5))
        floatingInfoWindowStatusText = text("Off", 11, COLOR_MUTED, false).withTop(2) as TextView
        infoCard.addView(floatingInfoWindowStatusText)

        floatingInfoWindowAutoCornerShiftToggle = CheckBox(this).apply {
            text = "Automatically move between screen corners"
            setTextColor(COLOR_TEXT)
            textSize = 13f
            isChecked = FloatingInfoWindowPrefs.isAutoCornerShiftEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                if (!updatingFloatingInfoWindowControls) {
                    FloatingInfoWindowPrefs.setAutoCornerShiftEnabled(this@MainActivity, checked)
                    refreshFloatingInfoWindowControls()
                }
            }
        }
        infoCard.addView(floatingInfoWindowAutoCornerShiftToggle.withTop(8))
        infoCard.addView(text(
            "Cycles bottom-right → top-right → top-left → bottom-left. Your manual X/Y position is kept when automatic movement is off.",
            10, COLOR_MUTED, false
        ).withTop(1))

        fun addSlider(key: String, title: String, min: Int, max: Int, value: Int, suffix: String, save: (Int) -> Unit) {
            val label = text("$title · $value$suffix", 11, COLOR_MUTED, false).withTop(8) as TextView
            infoCard.addView(label)
            val slider = SeekBar(this).apply {
                this.max = max - min
                progress = (value - min).coerceIn(0, max - min)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        val selected = min + progress
                        label.text = "$title · $selected$suffix"
                        if (fromUser && !updatingFloatingInfoWindowControls) save(selected)
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                    override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                })
            }
            infoCard.addView(slider)
            floatingInfoWindowSliders[key] = slider to label
        }
        addSlider("x", "Manual horizontal position · X", 0, 100, FloatingInfoWindowPrefs.xPercent(this), "%") { value -> FloatingInfoWindowPrefs.setXPercent(this, value) }
        addSlider("y", "Manual vertical position · Y", 0, 100, FloatingInfoWindowPrefs.yPercent(this), "%") { value -> FloatingInfoWindowPrefs.setYPercent(this, value) }
        addSlider("cornerInterval", "Time at each corner", 1, 60, FloatingInfoWindowPrefs.autoCornerShiftIntervalMinutes(this), " min") { value ->
            FloatingInfoWindowPrefs.setAutoCornerShiftIntervalMinutes(this, value)
        }
        addSlider("width", "Width", 35, 360, FloatingInfoWindowPrefs.widthDp(this), " dp") { value -> FloatingInfoWindowPrefs.setWidthDp(this, value) }
        addSlider("text", "Window text size", 5, 22, FloatingInfoWindowPrefs.textSp(this), " sp") { value -> FloatingInfoWindowPrefs.setTextSp(this, value) }
        addSlider("height", "Height", 35, 360, FloatingInfoWindowPrefs.heightDp(this), " dp") { value -> FloatingInfoWindowPrefs.setHeightDp(this, value) }
        addSlider("opacity", "Window opacity", 15, 80, FloatingInfoWindowPrefs.opacity(this), "%") { value -> FloatingInfoWindowPrefs.setOpacity(this, value) }
        val infoFillCheck = CheckBox(this).apply {
            text = "Fill floating information background"
            textSize = 13f
            setTextColor(COLOR_TEXT)
            isChecked = FloatingInfoWindowPrefs.isBackgroundFillEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                FloatingInfoWindowPrefs.setBackgroundFillEnabled(this@MainActivity, checked)
            }
        }
        infoCard.addView(infoFillCheck.withTop(7))
        addOverlayColorControl(infoCard, "Information text color", FloatingInfoWindowPrefs.textColor(this)) { FloatingInfoWindowPrefs.setTextColor(this, it) }
        addOverlayColorControl(infoCard, "Information background color", FloatingInfoWindowPrefs.backgroundColor(this)) { FloatingInfoWindowPrefs.setBackgroundColor(this, it) }

        infoCard.addView(text("INFORMATION LABEL STYLE", 10, COLOR_MUTED, true).withTop(12))
        floatingInfoWindowStyleSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item,
                listOf("Words + value", "Value + unit only", "Symbol / icon + value")).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            val initialStyleIndex = when (FloatingInfoWindowPrefs.displayStyle(this@MainActivity)) {
                FloatingInfoWindowPrefs.STYLE_VALUES -> 1
                FloatingInfoWindowPrefs.STYLE_ICONS -> 2
                else -> 0
            }
            setSelection(initialStyleIndex, false)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (position in 0..2) {
                        val style = when (position) {
                            1 -> FloatingInfoWindowPrefs.STYLE_VALUES
                            2 -> FloatingInfoWindowPrefs.STYLE_ICONS
                            else -> FloatingInfoWindowPrefs.STYLE_WORDS
                        }
                        FloatingInfoWindowPrefs.setDisplayStyle(this@MainActivity, style)
                    }
                }
            }
        }
        infoCard.addView(floatingInfoWindowStyleSpinner.withTop(4))

        infoCard.addView(text("INFORMATION TO DISPLAY", 10, COLOR_MUTED, true).withTop(12))
        val selectedFields = FloatingInfoWindowPrefs.selectedFields(this)
        FloatingInfoWindowPrefs.choices.forEach { choice ->
            val check = CheckBox(this).apply {
                text = choice.label
                textSize = 13f
                setTextColor(COLOR_TEXT)
                isChecked = choice.key in selectedFields
                setOnCheckedChangeListener { _, checked ->
                    if (!updatingFloatingInfoWindowControls) {
                        FloatingInfoWindowPrefs.setFieldEnabled(this@MainActivity, choice.key, checked)
                    }
                }
            }
            floatingInfoWindowChecks[choice.key] = check
            infoCard.addView(check)
        }

        floatingInfoWindowPermissionButton = Button(this).apply {
            isAllCaps = false
            text = "Allow display over other apps"
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "Could not open overlay permission settings", Toast.LENGTH_LONG).show()
                }
            }
        }
        infoCard.addView(floatingInfoWindowPermissionButton.withTop(8))
        root.addView(infoCard.withTop(10))
        refreshFloatingInfoWindowControls()
    }

    private fun addOverlayColorControl(parent: LinearLayout, title: String, initialColor: Int, save: (Int) -> Unit) {
        var currentColor = initialColor
        val button = Button(this).apply {
            isAllCaps = false
            text = "$title · ${overlayColorHex(currentColor)}"
            setOnClickListener {
                showOverlayColorPicker(title, currentColor) { selected ->
                    currentColor = selected
                    save(selected)
                    text = "$title · ${overlayColorHex(selected)}"
                }
            }
        }
        parent.addView(button.withTop(5))
    }

    private fun showOverlayColorPicker(title: String, initialColor: Int, onSelected: (Int) -> Unit) {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(4))
        }
        content.addView(text("Enter a HEX color or choose a preset", 12, COLOR_MUTED, false))
        val hexInput = EditText(this).apply {
            setSingleLine(true)
            hint = "#RRGGBB or #AARRGGBB"
            setText(overlayColorHex(initialColor))
            selectAll()
        }
        content.addView(hexInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })
        val presets = listOf(
            0xFFEFF6FF.toInt(), 0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF63E6D0.toInt(),
            0xFF38BDF8.toInt(), 0xFF60A5FA.toInt(), 0xFFA78BFA.toInt(), 0xFFFBBF24.toInt(),
            0xFFFB7185.toInt(), 0xFF34D399.toInt(), 0xFF0C1A26.toInt(), 0xFF334155.toInt()
        )
        presets.chunked(4).forEach { colors ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            colors.forEach { color ->
                val swatch = Button(this).apply {
                    text = " "
                    minWidth = dp(42)
                    minimumWidth = dp(42)
                    minHeight = dp(38)
                    minimumHeight = dp(38)
                    background = rounded(color, Color.argb(150, 150, 170, 190), 8)
                    contentDescription = overlayColorHex(color)
                    setOnClickListener { hexInput.setText(overlayColorHex(color)) }
                }
                row.addView(swatch, LinearLayout.LayoutParams(dp(48), dp(44)))
            }
            content.addView(row)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(content)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Apply", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = hexInput.text?.toString()?.trim().orEmpty()
                val parsed = try { Color.parseColor(if (raw.startsWith("#")) raw else "#$raw") } catch (_: Exception) { null }
                if (parsed == null) {
                    hexInput.error = "Enter a valid HEX color"
                } else {
                    onSelected(parsed)
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun overlayColorHex(color: Int): String = if (Color.alpha(color) == 255) {
        String.format(Locale.US, "#%06X", 0xFFFFFF and color)
    } else {
        String.format(Locale.US, "#%08X", color)
    }

    private fun onFloatingInfoWindowToggleChanged(enabled: Boolean) {
        FloatingInfoWindowPrefs.setEnabled(this, enabled)
        MonitorRecoveryScheduler.ensureScheduled(this)
        if (enabled) {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Allow Display over other apps to show the information window", Toast.LENGTH_LONG).show()
                try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
                catch (_: Exception) { }
            } else {
                try {
                    FloatingAppTimerService.start(this)
                    Toast.makeText(this, "Floating information window enabled", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    FloatingInfoWindowPrefs.setEnabled(this, false)
                    Toast.makeText(this, "Could not start floating information window: ${e.message ?: "system restriction"}", Toast.LENGTH_LONG).show()
                }
            }
        } else if (FloatingTimerPrefs.isEnabled(this)) {
            // Reconcile without ACTION_STOP because the timer must remain running.
            try { FloatingAppTimerService.start(this) } catch (_: Exception) { }
        } else {
            FloatingAppTimerService.stop(this)
        }
        refreshFloatingInfoWindowControls()
    }

    private fun refreshFloatingInfoWindowControls() {
        if (!::floatingInfoWindowToggle.isInitialized) return
        val enabled = FloatingInfoWindowPrefs.isEnabled(this)
        val overlayAllowed = Settings.canDrawOverlays(this)
        updatingFloatingInfoWindowControls = true
        floatingInfoWindowToggle.isChecked = enabled
        floatingInfoWindowAutoCornerShiftToggle.isChecked = FloatingInfoWindowPrefs.isAutoCornerShiftEnabled(this)
        FloatingInfoWindowPrefs.choices.forEach { choice ->
            floatingInfoWindowChecks[choice.key]?.isChecked = choice.key in FloatingInfoWindowPrefs.selectedFields(this)
        }
        floatingInfoWindowSliders["x"]?.first?.progress = FloatingInfoWindowPrefs.xPercent(this)
        floatingInfoWindowSliders["y"]?.first?.progress = FloatingInfoWindowPrefs.yPercent(this)
        floatingInfoWindowSliders["cornerInterval"]?.first?.progress = FloatingInfoWindowPrefs.autoCornerShiftIntervalMinutes(this) - 1
        floatingInfoWindowSliders["width"]?.first?.progress = FloatingInfoWindowPrefs.widthDp(this) - 35
        floatingInfoWindowSliders["text"]?.first?.progress = FloatingInfoWindowPrefs.textSp(this) - 5
        floatingInfoWindowSliders["height"]?.first?.progress = FloatingInfoWindowPrefs.heightDp(this) - 35
        floatingInfoWindowSliders["opacity"]?.first?.progress = FloatingInfoWindowPrefs.opacity(this) - 15
        if (::floatingInfoWindowStyleSpinner.isInitialized) {
            val styleIndex = when (FloatingInfoWindowPrefs.displayStyle(this)) {
                FloatingInfoWindowPrefs.STYLE_VALUES -> 1
                FloatingInfoWindowPrefs.STYLE_ICONS -> 2
                else -> 0
            }
            floatingInfoWindowStyleSpinner.setSelection(styleIndex, false)
        }
        updatingFloatingInfoWindowControls = false
        floatingInfoWindowStatusText.text = when {
            !enabled -> "Off"
            !overlayAllowed -> "Permission needed · Display over other apps"
            FloatingInfoWindowPrefs.selectedFields(this).isEmpty() -> "Enabled · Select at least one information field"
            FloatingInfoWindowPrefs.isOverlayHeartbeatFresh(this) -> if (FloatingInfoWindowPrefs.isAutoCornerShiftEnabled(this))
                "Active · Auto corner shifting · ${FloatingInfoWindowPrefs.autoCornerShiftIntervalMinutes(this)} min per corner"
            else "Active · Non-touchable · Tap-through"
            else -> if (FloatingInfoWindowPrefs.isAutoCornerShiftEnabled(this))
                "Enabled · Auto corner shifting · Waiting for overlay service"
            else "Enabled · Waiting for overlay service"
        }
        floatingInfoWindowPermissionButton.visibility = if (enabled && !overlayAllowed) View.VISIBLE else View.GONE
    }

    private fun floatingTimerInfoChoices(): List<Pair<String, String>> = listOf(
        FloatingTimerPrefs.INFO_NONE to "Do not display",
        FloatingTimerPrefs.INFO_SCREEN_TIME_TODAY to "Screen Time Today",
        FloatingTimerPrefs.INFO_CURRENT_APP_USAGE_TODAY to "Current App Usage Today",
        FloatingTimerPrefs.INFO_CURRENT_APP_SESSION to "Current App Session",
        FloatingTimerPrefs.INFO_CURRENT_APP_NAME to "Current App Name",
        FloatingTimerPrefs.INFO_TOTAL_APP_ATTRIBUTED_MAH_TODAY to "Total App-Attributed Battery Today (mAh)",
        FloatingTimerPrefs.INFO_WHOLE_DEVICE_DISCHARGE_TODAY to "Whole-Device Discharge Today (mAh)",
        FloatingTimerPrefs.INFO_CURRENT_APP_MAH_TODAY to "Current App Battery Today (mAh)",
        FloatingTimerPrefs.INFO_AVERAGE_TOTAL_POWER_TODAY to "Average Total Power Today · Screen-On (W)",
        FloatingTimerPrefs.INFO_CURRENT_APP_AVERAGE_POWER_TODAY to "Current App Average Power Today (W)",
        FloatingTimerPrefs.INFO_CURRENT_APP_AVERAGE_POWER_1M to "Current App Average Power · Last 1 Minute (W)",
        FloatingTimerPrefs.INFO_CURRENT_APP_AVERAGE_POWER_5M to "Current App Average Power · Last 5 Minutes (W)",
        FloatingTimerPrefs.INFO_DEVICE_AVERAGE_POWER_1M to "Whole-Device Average Power · Last 1 Minute (W)",
        FloatingTimerPrefs.INFO_DEVICE_AVERAGE_POWER_5M to "Whole-Device Average Power · Last 5 Minutes (W)",
        FloatingTimerPrefs.INFO_SCREEN_ON_REMAINING_TIME to "Estimated Screen-On Time Remaining",
        FloatingTimerPrefs.INFO_CURRENT_APP_REMAINING_TIME to "Estimated Current-App Time Remaining",
        FloatingTimerPrefs.INFO_BATTERY_LEVEL to "Battery Level",
        FloatingTimerPrefs.INFO_BATTERY_TEMPERATURE to "Battery Temperature",
        FloatingTimerPrefs.INFO_CHARGING_STATUS to "Charging Status"
    )

    private fun createFloatingTimerInfoSpinner(initialValue: String, onSelected: (String) -> Unit): Spinner = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item,
            floatingTimerInfoChoices().map { it.second }).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        setSelection(floatingTimerInfoIndex(initialValue), false)
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (updatingFloatingTimerModeControls) return
                onSelected(floatingTimerInfoChoices().getOrNull(position)?.first ?: FloatingTimerPrefs.INFO_NONE)
            }
        }
    }

    private fun floatingTimerInfoIndex(info: String): Int =
        floatingTimerInfoChoices().indexOfFirst { it.first == info }.takeIf { it >= 0 } ?: 0

    private fun refreshFloatingTimerModeSpinners() {
        if (!::floatingTimerMode1Row1Spinner.isInitialized ||
            !::floatingTimerMode1Row2Spinner.isInitialized ||
            !::floatingTimerMode1Row3Spinner.isInitialized ||
            !::floatingTimerMode1Row4Spinner.isInitialized ||
            !::floatingTimerMode2Row1Spinner.isInitialized ||
            !::floatingTimerMode2Row2Spinner.isInitialized ||
            !::floatingTimerMode2Row3Spinner.isInitialized ||
            !::floatingTimerMode2Row4Spinner.isInitialized) return
        updatingFloatingTimerModeControls = true
        floatingTimerMode1Row1Spinner.setSelection(floatingTimerInfoIndex(FloatingTimerPrefs.mode1Row1(this)), false)
        floatingTimerMode1Row2Spinner.setSelection(floatingTimerInfoIndex(FloatingTimerPrefs.mode1Row2(this)), false)
        floatingTimerMode1Row3Spinner.setSelection(floatingTimerInfoIndex(FloatingTimerPrefs.mode1Row3(this)), false)
        floatingTimerMode1Row4Spinner.setSelection(floatingTimerInfoIndex(FloatingTimerPrefs.mode1Row4(this)), false)
        floatingTimerMode2Row1Spinner.setSelection(floatingTimerInfoIndex(FloatingTimerPrefs.mode2Row1(this)), false)
        floatingTimerMode2Row2Spinner.setSelection(floatingTimerInfoIndex(FloatingTimerPrefs.mode2Row2(this)), false)
        floatingTimerMode2Row3Spinner.setSelection(floatingTimerInfoIndex(FloatingTimerPrefs.mode2Row3(this)), false)
        floatingTimerMode2Row4Spinner.setSelection(floatingTimerInfoIndex(FloatingTimerPrefs.mode2Row4(this)), false)
        updatingFloatingTimerModeControls = false
    }

    private fun infoHeader(
        title: String,
        message: String,
        size: Int = 16,
        color: Int = COLOR_TEXT,
        bold: Boolean = true
    ): LinearLayout = infoTitleRow(text(title, size, color, bold), message)

    private fun infoTitleRow(titleView: TextView, message: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val rawTitle = titleView.text?.toString().orEmpty()
        val symbol = sectionSymbol(rawTitle)
        if (symbol.isNotBlank() && !rawTitle.startsWith(symbol)) titleView.text = "$symbol  $rawTitle"
        titleView.setLineSpacing(dp(1).toFloat(), 1f)
        addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(InfoPopup.icon(this@MainActivity, message), LinearLayout.LayoutParams(dp(30), dp(30)).apply {
            marginStart = dp(8)
        })
    }

    private fun sectionSymbol(title: String): String {
        val value = title.lowercase(Locale.ROOT)
        return when {
            "battery" in value || "energy" in value || "charging" in value -> "▣"
            "usb" in value || "device" in value || "charger" in value -> "⌁"
            "screen" in value || "app usage" in value || "foreground" in value -> "▦"
            "hour" in value || "24-hour" in value || "timeline" in value -> "◷"
            "service" in value || "monitor" in value || "permission" in value -> "◉"
            "backup" in value -> "⇧"
            "history" in value -> "◷"
            else -> "◇"
        }
    }

    private fun pageContent(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        // Keep the final scrollable content clear of the floating bottom navigation.
        setPadding(dp(2), dp(5), dp(2), dp(78))
    }

    private fun showPage(page: String) {
        currentPage = when (page) {
            PAGE_HOME -> PAGE_HOME
            PAGE_USB -> PAGE_USB
            PAGE_USAGE -> PAGE_USAGE
            PAGE_24H -> PAGE_24H
            PAGE_BATTERY -> PAGE_BATTERY
            PAGE_SERVICE -> PAGE_SERVICE
            else -> PAGE_HOME
        }
        if (currentPage != PAGE_HOME) manualHomeRefreshPending = false
        val pageWasAlreadyCreated = when (currentPage) {
            PAGE_HOME -> ::homePage.isInitialized
            PAGE_USB -> ::usbPage.isInitialized
            PAGE_USAGE -> ::usagePage.isInitialized
            PAGE_BATTERY -> ::batteryPage.isInitialized
            PAGE_24H -> ::hourlyPage.isInitialized
            PAGE_SERVICE -> ::servicePage.isInitialized
            else -> false
        }
        ensurePageCreated(currentPage)

        if (::homePage.isInitialized) homePage.visibility = if (currentPage == PAGE_HOME) View.VISIBLE else View.GONE
        if (::usbPage.isInitialized) usbPage.visibility = if (currentPage == PAGE_USB) View.VISIBLE else View.GONE
        if (::usagePage.isInitialized) usagePage.visibility = if (currentPage == PAGE_USAGE) View.VISIBLE else View.GONE
        if (::batteryPage.isInitialized) batteryPage.visibility = if (currentPage == PAGE_BATTERY) View.VISIBLE else View.GONE
        if (::hourlyPage.isInitialized) hourlyPage.visibility = if (currentPage == PAGE_24H) View.VISIBLE else View.GONE
        if (::servicePage.isInitialized) servicePage.visibility = if (currentPage == PAGE_SERVICE) View.VISIBLE else View.GONE

        styleTab(homeTab, currentPage == PAGE_HOME)
        styleTab(usbTab, currentPage == PAGE_USB)
        styleTab(usageTab, currentPage == PAGE_USAGE)
        styleTab(batteryTab, currentPage == PAGE_BATTERY)
        styleTab(hourlyTab, currentPage == PAGE_24H)
        styleTab(serviceTab, currentPage == PAGE_SERVICE)
        if (currentPage != PAGE_USAGE) uiHandler.removeCallbacks(usageSecondRefresh)
        syncUiAutoRefreshSchedulers()
        // Live Battery Health continues to update even when general automatic UI refresh is off.
        startBatteryHealthSecondRefreshIfVisible(forceSummaryRefresh = true)

        if (!activityResumed) return
        val shouldRefreshOnEntry = UiAutoRefreshPrefs.isEnabled(this) || !pageWasAlreadyCreated
        if (!shouldRefreshOnEntry) return
        when (currentPage) {
            PAGE_HOME -> refreshHomeDashboard(force = true)
            PAGE_USB -> refreshUsbPage()
            PAGE_USAGE -> {
                collectUsageNow(refreshUiWhenDone = true, targetPage = currentPage)
                renderUsageAnalytics()
                startUsageSecondRefreshIfVisible()
            }
            PAGE_24H -> refresh24HourProfile(force = true)
            PAGE_BATTERY -> {
                collectUsageNow(refreshUiWhenDone = true, targetPage = currentPage)
                refreshBatteryPage()
            }
            PAGE_SERVICE -> refreshServicePage()
        }
    }

    /** Manual refresh always works, regardless of the optional automatic-refresh preference. */
    private fun refreshVisiblePageManually() {
        val targetPage = currentPage
        manualHomeRefreshPending = targetPage == PAGE_HOME
        refreshCurrentPageData()
        collectUsageNow(refreshUiWhenDone = true, targetPage = targetPage)
        Toast.makeText(this, "Refreshing ${pageDisplayName(targetPage)}", Toast.LENGTH_SHORT).show()
    }

    private fun pageDisplayName(page: String): String = when (page) {
        PAGE_HOME -> "Home"
        PAGE_USB -> "USB"
        PAGE_USAGE -> "Usage"
        PAGE_BATTERY -> "Battery"
        PAGE_24H -> "24H"
        PAGE_SERVICE -> "Settings"
        else -> "page"
    }

    private fun navTab(iconRes: Int, description: String, selected: Boolean): ImageView = ImageView(this).apply {
        setImageResource(iconRes)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(0, 0, 0, 0)
        contentDescription = description
        tooltipText = description
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        styleTab(this, selected)
    }

    private fun styleTab(view: ImageView, selected: Boolean) {
        view.isSelected = selected
        view.imageTintList = android.content.res.ColorStateList.valueOf(if (selected) COLOR_ACCENT_DARK else COLOR_TEXT)
        val item = view.parent as? LinearLayout ?: return
        item.background = rounded(if (selected) Color.rgb(25, 63, 68) else Color.TRANSPARENT,
            if (selected) Color.rgb(38, 105, 105) else Color.TRANSPARENT, 15)
        // The compact floating dock is icon-only; the parent background marks selection.
    }

    private fun horizontalRow(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

    private fun toggleMonitoring() {
        if (Prefs.isMonitoringEnabled(this)) {
            Prefs.setMonitoringEnabled(this, false)
            stopService(Intent(this, MonitorService::class.java))
            MonitorRecoveryScheduler.ensureScheduled(this)
            Toast.makeText(this, "USB monitoring stopped", Toast.LENGTH_SHORT).show()
        } else {
            Prefs.setMonitoringEnabled(this, true)
            startMonitorService()
            if (Prefs.isMonitoringEnabled(this) && Prefs.isAutoRecoveryEnabled(this)) MonitorRecoveryScheduler.ensureScheduled(this)
            Toast.makeText(this, "USB and charging monitoring enabled", Toast.LENGTH_SHORT).show()
        }
        if (currentPage == PAGE_USB) refreshUsbPage()
        if (currentPage == PAGE_SERVICE) refreshServicePage()
    }

    private fun startMonitorService() {
        try {
            val intent = Intent(this, MonitorService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
        } catch (e: Exception) {
            Prefs.setMonitoringEnabled(this, false)
            Prefs.setServiceAlive(this, false)
            MonitorRecoveryScheduler.ensureScheduled(this)
            Toast.makeText(this, "Could not start monitoring: ${e.message ?: "system restriction"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun toggleUsageBackgroundTracking() {
        if (UsageTrackingPrefs.isEnabled(this)) {
            UsageTrackingPrefs.setEnabled(this, false)
            if (BatteryTrackingPrefs.isEnabled(this) || BatterySessionCapturePrefs.isEnabled(this)) UsageTrackingService.start(this) else UsageTrackingService.stop(this)
            MonitorRecoveryScheduler.ensureScheduled(this)
            Toast.makeText(this, "Background usage updates stopped", Toast.LENGTH_SHORT).show()
        } else {
            if (!usageCollector.hasUsageAccess()) {
                // Remember the user's explicit request; the service is started automatically when
                // Usage Access is granted and the user returns to this app.
                UsageTrackingPrefs.setEnabled(this, true)
                Toast.makeText(this, "Grant Usage Access; background updates will start when you return", Toast.LENGTH_LONG).show()
                try { startActivity(usageCollector.usageAccessIntent()) } catch (_: Exception) { }
                return
            }
            try {
                UsageTrackingPrefs.setEnabled(this, true)
                MonitorRecoveryScheduler.ensureScheduled(this)
                UsageTrackingService.start(this)
                Toast.makeText(this, "Background usage updates enabled", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                UsageTrackingPrefs.setEnabled(this, false)
                MonitorRecoveryScheduler.ensureScheduled(this)
                Toast.makeText(this, "Could not start background updates: ${e.message ?: "system restriction"}", Toast.LENGTH_LONG).show()
            }
        }
        if (currentPage == PAGE_USAGE) renderUsageAnalytics()
        if (currentPage == PAGE_SERVICE) refreshServicePage()
    }

    private fun toggleBatteryTracking() {
        val enabled = !BatteryTrackingPrefs.isEnabled(this)
        if (enabled) BatteryStatsCollector.resetTrackingBaseline(this)
        BatteryTrackingPrefs.setEnabled(this, enabled)
        if (enabled) {
            MonitorRecoveryScheduler.ensureScheduled(this)
            try {
                UsageTrackingService.start(this)
                BatteryStatsCollector.sampleAsync(this, force = true)
            } catch (e: Exception) {
                BatteryTrackingPrefs.setLastStatus(this, "Could not start battery sampling: ${e.message ?: "system restriction"}")
            }
            Toast.makeText(
                this,
                if (usageCollector.hasUsageAccess() || ForegroundAccessibilityState.isAvailable(this))
                    "Per-app battery estimates enabled. Battery-current sampling started."
                else
                    "Battery sampling is on. Grant Usage Access or enable the foreground detector to attribute mAh to individual apps.",
                Toast.LENGTH_LONG
            ).show()
        } else {
            if (UsageTrackingPrefs.isEnabled(this) || BatterySessionCapturePrefs.isEnabled(this)) UsageTrackingService.start(this) else UsageTrackingService.stop(this)
            // Resolve pending session battery state as unavailable after the user disables it.
            try { UsageCompactionScheduler.enqueue(this, force = true) } catch (_: Exception) { }
            Toast.makeText(this, "Per-app battery estimates disabled", Toast.LENGTH_SHORT).show()
        }
        if (currentPage == PAGE_BATTERY) refreshBatteryPage()
        if (currentPage == PAGE_SERVICE) refreshServicePage()
    }

    private fun onFloatingTimerToggleChanged(enabled: Boolean) {
        FloatingTimerPrefs.setEnabled(this, enabled)
        MonitorRecoveryScheduler.ensureScheduled(this)
        if (!enabled) {
            FloatingAppTimerService.stop(this)
            Toast.makeText(this, "Floating app timer turned off", Toast.LENGTH_SHORT).show()
        } else {
            when {
                !Settings.canDrawOverlays(this) -> {
                    Toast.makeText(this, "Allow Display over other apps to show the timer", Toast.LENGTH_LONG).show()
                    try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) } catch (_: Exception) { }
                }
                !usageCollector.hasUsageAccess() -> {
                    Toast.makeText(this, "Grant Usage Access to detect the current app", Toast.LENGTH_LONG).show()
                    try { startActivity(usageCollector.usageAccessIntent()) } catch (_: Exception) { }
                }
                else -> {
                    try {
                        FloatingAppTimerService.start(this)
                        Toast.makeText(this, "Floating app timer enabled", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        FloatingTimerPrefs.setEnabled(this, false)
                        Toast.makeText(this, "Could not start floating timer: ${e.message ?: "system restriction"}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        refreshFloatingTimerControls()
    }

    private fun syncFloatingTimerService() {
        MonitorRecoveryScheduler.ensureScheduled(this)
        val timerEnabled = FloatingTimerPrefs.isEnabled(this)
        val infoEnabled = FloatingInfoWindowPrefs.isEnabled(this)
        if (!timerEnabled && !infoEnabled) {
            FloatingTimerPrefs.setServiceAlive(this, false)
            refreshFloatingTimerControls()
            refreshFloatingInfoWindowControls()
            return
        }
        val canStartForTimer = timerEnabled && usageCollector.hasUsageAccess()
        val canStartForInfo = infoEnabled
        if (Settings.canDrawOverlays(this) && (canStartForTimer || canStartForInfo)) {
            // The information-only overlay does not require Usage Access. The timer's
            // foreground-app labels continue to require it as before.
            try {
                FloatingAppTimerService.start(this)
            } catch (_: Exception) {
                FloatingTimerPrefs.setServiceAlive(this, false)
            }
        }
        refreshFloatingTimerControls()
        refreshFloatingInfoWindowControls()
    }

    private fun toggleFloatingTimerMahMeter() {
        if (FloatingTimerPrefs.isMahMeterEnabled(this)) {
            FloatingTimerPrefs.disableMahMeter(this)
            Toast.makeText(this, "mAh Meter disabled", Toast.LENGTH_SHORT).show()
        } else {
            val baseline = readTodayBatteryReconciliation()
            if (baseline == null) {
                Toast.makeText(this, "Could not read today's app-attributed battery totals. Try again.", Toast.LENGTH_LONG).show()
                return
            }
            val now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            val dateKey = LocalDate.now(zone).toString()
            val start = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
            val db = try { UsageAnalyticsDb(this) } catch (_: Exception) { null }
            val screenOn = try { db?.screenRangeSummary(start, now, 1, now)?.totalMillis?.coerceAtLeast(0L) } catch (_: Exception) { null }
            finally { try { db?.close() } catch (_: Exception) { } }
            if (screenOn == null || !FloatingTimerPrefs.enableMahMeter(
                    this, screenOn, baseline.appAttributedMah, dateKey, FloatingTimerPrefs.lastBaseModeSecond(this),
                    baseline.appAttributedJoules, baseline.appEnergyAttributionMillis
                )) {
                Toast.makeText(this, "Could not start mAh Meter. Try again.", Toast.LENGTH_LONG).show()
                return
            }
            Toast.makeText(this, "mAh Meter enabled · Hold the floating timer for 3 seconds to activate Mode 3", Toast.LENGTH_SHORT).show()
        }
        refreshFloatingTimerControls()
    }

    private fun toggleFloatingTimerDischargeSessionMeter() {
        val enabled = !FloatingTimerPrefs.isDischargeSessionMeterEnabled(this)
        FloatingTimerPrefs.setDischargeSessionMeterEnabled(this, enabled)
        Toast.makeText(
            this,
            if (enabled) "Discharge Session Meter enabled · Tap the floating timer to reach Mode 4"
            else "Discharge Session Meter disabled",
            Toast.LENGTH_SHORT
        ).show()
        refreshBatteryControls()
    }

    /** Reads one reconciled daily snapshot for all mAh Meter baseline dimensions. */
    private fun readTodayBatteryReconciliation(): UsageAnalyticsDb.BatteryReconciliation? {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val start = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
        val db = try { UsageAnalyticsDb(this) } catch (_: Exception) { return null }
        return try {
            db.batteryReconciliationBetween(start, now + 1L, now)
        } catch (_: Exception) {
            null
        } finally {
            try { db.close() } catch (_: Exception) { }
        }
    }

    private fun refreshFloatingTimerControls() {
        if (!::floatingTimerToggle.isInitialized) return
        val enabled = FloatingTimerPrefs.isEnabled(this)
        val overlayAllowed = Settings.canDrawOverlays(this)
        val usageAllowed = usageCollector.hasUsageAccess()
        updatingFloatingTimerControl = true
        floatingTimerToggle.isChecked = enabled
        updatingFloatingTimerControl = false
        floatingTimerStatusText.text = when {
            !enabled -> "Off"
            !overlayAllowed -> "Permission needed · Display over other apps"
            !usageAllowed -> "Permission needed · Usage Access"
            FloatingTimerPrefs.isServiceHeartbeatFresh(this) -> "Active"
            else -> "Enabled · Starting or waiting for Android"
        }
        floatingTimerPermissionButton.visibility = if (enabled && (!overlayAllowed || !usageAllowed)) View.VISIBLE else View.GONE
        floatingTimerPermissionButton.text = if (!overlayAllowed) "Allow display over other apps" else "Grant Usage Access"
        floatingTimerSizeLabel.text = "Timer size · ${FloatingTimerPrefs.sizeSp(this)} sp"
        floatingTimerOpacityLabel.text = "Opacity · ${FloatingTimerPrefs.opacity(this)}%"
        refreshBatteryControls()
        if (::floatingTimerTimeFormatSpinner.isInitialized) {
            updatingFloatingTimerTimeFormat = true
            floatingTimerTimeFormatSpinner.setSelection(
                if (FloatingTimerPrefs.timeFormat(this) == FloatingTimerPrefs.TIME_FORMAT_HYBRID) 1 else 0,
                false
            )
            updatingFloatingTimerTimeFormat = false
        }
        refreshFloatingTimerModeSpinners()
        refreshFloatingInfoWindowControls()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
    }

    private fun refreshUsbPage() {
        if (!::database.isInitialized || !::todayValue.isInitialized) return
        val stats = try { database.getStats() } catch (_: Exception) { return }
        todayValue.text = stats.today.toString()
        weekValue.text = stats.week.toString()
        monthValue.text = stats.month.toString()
        lifetimeValue.text = stats.lifetime.toString()
        infoText.text = "Currently connected: ${stats.currentlyConnected}  •  USB models seen: ${stats.uniqueModels}"

        renderDeviceSummaries()
        renderChargingSummary()
        renderActiveDevices()
        renderHistory()
    }

    private fun openForegroundAccessibilitySettings() {
        val openSettings = {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "Could not open Accessibility settings", Toast.LENGTH_LONG).show()
            }
        }
        if (ForegroundAccessibilityState.isEnabled(this)) {
            openSettings()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("Enable foreground app detection?")
            .setMessage(
                "Prime ON will use Android Accessibility Service to identify which application window has input focus. " +
                    "It stores application package names and timestamps locally to calculate app-usage and screen-time totals. " +
                    "This detector does not read or save page text, typed input, passwords, or screenshots, and it does not send this " +
                    "focus information to a server. Accessibility access is a powerful permission; enable it only if you agree. " +
                    "You can disable it at any time in Android Settings."
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Continue to settings") { _, _ -> openSettings() }
            .show()
    }

    private fun compactBatteryStatus(status: String): String {
        val normalized = status.lowercase(Locale.ROOT)
        return when {
            "charging detected" in normalized -> "Charging · Estimates paused"
            "does not expose a usable" in normalized || "no usable battery-current" in normalized -> "Sensor unavailable"
            "baseline saved" in normalized || "waiting for the first" in normalized -> "Waiting for samples"
            "baseline refreshed" in normalized -> "Sampling gap · New baseline"
            "sampling error" in normalized || "could not start" in normalized ->
                "Error · ${status.substringAfter(":", status).trim().take(54)}"
            "recording foreground-attributed" in normalized -> "Recording estimates · Current sensor"
            "charge-counter" in normalized || "charge counter" in normalized -> "Recording estimates · Charge counter"
            status.isBlank() -> "Waiting for samples"
            else -> status.take(62)
        }
    }

    private fun onClearUserDataTap() {
        clearUserDataTapCount += 1
        clearUserDataTapResetRunnable?.let(uiHandler::removeCallbacks)
        val reset = Runnable {
            clearUserDataTapCount = 0
            if (::clearUserDataProgressText.isInitialized) {
                clearUserDataProgressText.text = "0 / 7 taps · Tap the button seven times within 8 seconds to unlock confirmation."
            }
        }
        clearUserDataTapResetRunnable = reset
        uiHandler.postDelayed(reset, 8_000L)
        clearUserDataProgressText.text = "$clearUserDataTapCount / 7 taps"
        if (clearUserDataTapCount >= 7) {
            uiHandler.removeCallbacks(reset)
            clearUserDataTapResetRunnable = null
            clearUserDataTapCount = 0
            clearUserDataProgressText.text = "Unlocked · Final confirmation required"
            AlertDialog.Builder(this)
                .setTitle("Clear selected tracking data?")
                .setMessage(
                    "This permanently deletes charging-session history, screen-on time history, app-usage history, " +
                        "app-attributed battery records, whole-device battery samples and battery tracking history.\n\n" +
                        "All USB peripheral connection/disconnection records will be preserved. App settings, permissions, " +
                        "floating-timer configuration, mAh Meter ON/OFF setting and service configuration will also be preserved."
                )
                .setNegativeButton("Cancel") { _, _ ->
                    clearUserDataProgressText.text = "Cancelled · No data was deleted."
                }
                .setPositiveButton("Clear selected data") { _, _ -> clearSelectedTrackingData() }
                .show()
        }
    }

    /** Selects inclusive local-calendar dates before showing a deletion preview. */
    private fun chooseTrackingHistoryDateRange() {
        val today = LocalDate.now(ZoneId.systemDefault())
        val initialStart = today.minusDays(6L)
        showScreenDatePicker(initialStart) { startDate ->
            showScreenDatePicker(maxOf(today, startDate), minimumDate = startDate) { endDate ->
                previewTrackingHistoryClear(startDate, endDate)
            }
        }
    }

    private fun previewTrackingHistoryClear(startDate: LocalDate, endDate: LocalDate) {
        if (endDate.isBefore(startDate)) return
        val zone = ZoneId.systemDefault()
        val startInclusive = startDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val endExclusive = endDate.plusDays(1L).atStartOfDay(zone).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        try {
            val previews = ForegroundAttributionCoordinator.withAttributionLock {
                usageCollector.runExclusively {
                    UsageCompactionMutex.lock.lock()
                    try {
                        Triple(
                            usageDb.previewTrackingHistoryClear(startInclusive, endExclusive, now),
                            database.previewPowerHistoryClearBetween(startInclusive, endExclusive, now),
                            BatteryHealth.previewHistoryClearBetween(this, startInclusive, endExclusive, now)
                        )
                    } finally {
                        UsageCompactionMutex.lock.unlock()
                    }
                }
            }
            val usage = previews.first
            val power = previews.second
            val health = previews.third
            val dateFormatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())
            val boundarySessions = usage.boundaryScreenSessions + usage.boundaryAppSessions +
                power.boundarySessions + health.boundarySessions
            val message = buildString {
                append("Selected dates: ")
                append(startDate.format(dateFormatter))
                append(" – ")
                append(endDate.format(dateFormatter))
                append(" (inclusive)\n\n")
                append("Records found for deletion:\n")
                append("• App sessions: ${usage.appSessions} (${usage.boundaryAppSessions} cross a date boundary)\n")
                append("• Screen sessions: ${usage.screenSessions} (${usage.boundaryScreenSessions} cross a date boundary)\n")
                append("• Currently open app/screen sessions: ${usage.openAppSessions} / ${usage.openScreenSessions}\n")
                append("• Charging/power-source sessions: ${power.sessions} (${power.boundarySessions} cross a date boundary)\n")
                append("• Battery-health sessions: ${health.sessions} (${health.boundarySessions} cross a date boundary)\n")
                append("• Battery-health samples / threshold records: ${health.samples} / ${health.thresholdRecords}\n")
                append("• App battery samples / battery-attribution session rows / processed usage events: ")
                append("${usage.appBatterySamples} / ${usage.batteryAppSessionRows} / ${usage.processedUsageEvents}\n")
                append("• Battery-attribution / device-energy / app-energy intervals: ")
                append("${usage.batteryAttributionIntervals} / ${usage.devicePowerIntervals} / ${usage.appPowerIntervals}\n")
                append("• App power streak records: ${usage.appPowerStreaks}\n")
                append("• Hourly / daily aggregate rows: ${usage.hourlyAggregateRows} / ${usage.dailyAggregateRows}\n\n")
                if (boundarySessions > 0) {
                    append("WHOLE-SESSION RULE: $boundarySessions retained sessions cross the selected date boundaries. Each overlapping session will be deleted completely, including its portions outside the selected dates.\n\n")
                } else {
                    append("Whole sessions overlapping the selected dates will be deleted.\n\n")
                }
                append("Older app and screen sessions may already have been compacted into hourly/daily summaries. Their selected date buckets can be deleted, but individual old session records cannot be reconstructed or split.\n\n")
                append("USB peripheral connection/disconnection history, settings, permissions and service configuration will be preserved. If an active session or today's sampling baseline is affected, monitoring will continue with a fresh session/baseline.")
            }
            AlertDialog.Builder(this)
                .setTitle("Review tracking-history deletion")
                .setMessage(message)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete selected data") { _, _ ->
                    clearTrackingHistoryDates(startDate, endDate)
                }
                .show()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not preview selected history: ${e.message ?: "database error"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun clearTrackingHistoryDates(startDate: LocalDate, endDate: LocalDate) {
        if (endDate.isBefore(startDate)) return
        val zone = ZoneId.systemDefault()
        val startInclusive = startDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val endExclusive = endDate.plusDays(1L).atStartOfDay(zone).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val includesToday = !today.isBefore(startDate) && !today.isAfter(endDate)
        try {
            val usageResult = ForegroundAttributionCoordinator.withAttributionLock {
                val result = usageCollector.runExclusively {
                    UsageCompactionMutex.lock.lock()
                    try {
                        val cleared = usageDb.clearTrackingHistoryBetween(startInclusive, endExclusive, now)
                        // These stores use separate databases. Each deletion is transactional;
                        // only the power-source ledger is cleared here, never USB device sessions.
                        database.clearPowerSessionsBetween(startInclusive, endExclusive, now)
                        BatteryHealth.clearHistoryBetween(this, startInclusive, endExclusive, now)
                        if (includesToday) usageCollector.resetCollectionWatermark(now)
                        cleared
                    } finally {
                        UsageCompactionMutex.lock.unlock()
                    }
                }

                // Keep the attribution gate closed until transient baselines have been reset;
                // otherwise a battery worker could sample between history deletion and rebase.
                val resetAppBaseline = includesToday || result.batteryBaselineCleared ||
                    result.preview.openAppSessions > 0
                val resetDeviceBaseline = includesToday || result.remainingDischargeBaselineCleared ||
                    result.preview.openScreenSessions > 0
                if (resetAppBaseline) {
                    BatteryStatsCollector.resetTrackingBaseline(this)
                    BatteryTrackingPrefs.setLastStatus(this, "Selected history cleared. Waiting for a fresh battery sample.")
                }
                if (resetDeviceBaseline) RemainingDischargeMonitor.resetBaseline(this)
                result
            }

            // Restore a fresh live foreground interval when the deleted range removed an open
            // session. Reconciliation does not change the user's monitoring or permission settings.
            if (ForegroundAccessibilityState.isAvailable(this)) {
                ForegroundAttributionCoordinator.requestImmediateForegroundReconciliation(1_500L)
            } else if ((UsageTrackingPrefs.isEnabled(this) || BatteryTrackingPrefs.isEnabled(this)) && usageCollector.hasUsageAccess()) {
                usageCollector.seedCurrentForegroundSession(now)
            }

            // If a charging session overlapped the selected dates, the full-session rule may
            // have removed the active row. Re-open it from now when a source is still connected.
            database.syncPowerState(
                currentPowerSourceType(), now, estimated = false,
                note = "Started after selected-date tracking-history clear"
            )

            if (includesToday && FloatingTimerPrefs.isMahMeterEnabled(this)) {
                val dateKey = today.toString()
                FloatingTimerPrefs.resetMahMeterBaselines(
                    this, 0L, 0.0, dateKey, FloatingTimerPrefs.mahMeterPreviousModeSecond(this)
                )
            }
            UsageTrackingPrefs.clearCollectionError(this, "UsageEvents")
            UsageTrackingPrefs.clearCollectionError(this, "Accessibility")
            if (BatteryTrackingPrefs.isEnabled(this)) {
                try { BatteryStatsCollector.sampleAsync(this, force = true) } catch (_: Exception) { }
            }
            val formatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())
            Toast.makeText(
                this,
                "Tracking history cleared: ${startDate.format(formatter)} – ${endDate.format(formatter)}. USB peripheral history and settings were preserved.",
                Toast.LENGTH_LONG
            ).show()
            refreshCurrentPageData()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not complete selected-date clear: ${e.message ?: "database error"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun clearSelectedTrackingData() {
        val now = System.currentTimeMillis()
        try {
            usageCollector.runExclusively {
                UsageCompactionMutex.lock.lock()
                try {
                    usageDb.clearAllTrackingHistory()
                    database.clearChargingHistory()
                    // Commit the new event watermark while no UsageEvents collection can race the clear.
                    usageCollector.resetCollectionWatermark(now)
                } finally {
                    UsageCompactionMutex.lock.unlock()
                }
                // Keep foreground and battery sampling blocked until every reset baseline is ready.
                // This prevents a worker from writing a new interval against the just-cleared data.
                BatteryStatsCollector.resetTrackingBaseline(this)
                BatteryHealth.clearHistory(this)
            }
            // Start UsageEvents from the reset moment; do not replay older Android usage events.
            BatteryTrackingPrefs.setLastStatus(this, "History cleared. Waiting for a fresh battery sample.")
            // Rebase the display-only meter without changing its enabled or active state.
            if (FloatingTimerPrefs.isMahMeterEnabled(this)) {
                val dateKey = LocalDate.now(ZoneId.systemDefault()).toString()
                FloatingTimerPrefs.resetMahMeterBaselines(
                    this, 0L, 0.0, dateKey, FloatingTimerPrefs.mahMeterPreviousModeSecond(this)
                )
            }
            UsageTrackingPrefs.clearCollectionError(this, "UsageEvents")
            UsageTrackingPrefs.clearCollectionError(this, "Accessibility")
            // Clear Accessibility's remembered app focus and start a fresh foreground session.
            sendBroadcast(Intent(ForegroundWindowAccessibilityService.ACTION_RESUME_DATABASE).setPackage(packageName))
            // If the phone is currently charging, create a new power record starting now.
            database.syncPowerState(currentPowerSourceType(), now, estimated = false, note = "Started after tracking history reset")
            if (BatteryTrackingPrefs.isEnabled(this) || UsageTrackingPrefs.isEnabled(this)) {
                try { UsageTrackingService.start(this) } catch (_: Exception) { }
            }
            if (BatteryTrackingPrefs.isEnabled(this)) {
                try { BatteryStatsCollector.sampleAsync(this, force = true) } catch (_: Exception) { }
            }
            clearUserDataProgressText.text = "Tracking history cleared · USB records and settings preserved"
            Toast.makeText(this, "Tracking history cleared. USB connection records and settings were preserved.", Toast.LENGTH_LONG).show()
            refreshCurrentPageData()
        } catch (e: Exception) {
            clearUserDataProgressText.text = "Could not complete reset · Check database status"
            Toast.makeText(this, "Could not clear tracking history: ${e.message ?: "database error"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun currentPowerSourceType(): String? {
        val battery = try { registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } catch (_: Exception) { null }
        val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        return when {
            (plugged and BatteryManager.BATTERY_PLUGGED_USB) != 0 -> "USB power"
            (plugged and BatteryManager.BATTERY_PLUGGED_AC) != 0 -> "AC power"
            (plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0 -> "Wireless power"
            plugged != 0 -> "Other power"
            else -> null
        }
    }

    private fun refreshServicePage() {
        if (!::monitorButton.isInitialized) return
        val monitoring = Prefs.isMonitoringEnabled(this)
        val monitorAlive = Prefs.isServiceAlive(this)
        monitorButton.text = if (monitoring) "Stop USB monitoring" else "Start USB monitoring"
        statusText.text = if (!usbHostSupported) "USB host not supported on this device" else when {
            monitoring && monitorAlive -> if (Prefs.isAutoRecoveryEnabled(this)) "Active · Auto-recovery on" else "Active · Auto-recovery off"
            monitoring -> "Enabled · Service not confirmed"
            else -> "Off"
        }
        autoRecoveryCheckBox.isChecked = Prefs.isAutoRecoveryEnabled(this)

        val usageGranted = usageCollector.hasUsageAccess()
        val backgroundOn = UsageTrackingPrefs.isEnabled(this)
        val accessibilityEnabled = ForegroundAccessibilityState.isEnabled(this)
        val accessibilityConnected = ForegroundAccessibilityState.isConnected(this)
        usagePermissionButton.visibility = if (usageGranted) View.GONE else View.VISIBLE
        usageBackgroundButton.text = if (backgroundOn) "Stop background updates" else "Start background updates"
        val collectionError = UsageTrackingPrefs.lastCollectionError(this)
        usageStatusText.text = if (!collectionError.isNullOrBlank()) {
            "Collection error · ${collectionError.take(58)}"
        } else when {
            accessibilityEnabled && accessibilityConnected && backgroundOn && UsageTrackingPrefs.isServiceAlive(this) -> "Active · Focus detection + UsageEvents"
            accessibilityEnabled && accessibilityConnected -> "Active · Focus detection"
            !usageGranted && !accessibilityEnabled -> "Permission missing · Usage Access or foreground detection"
            backgroundOn && UsageTrackingPrefs.isServiceAlive(this) -> "Active · Background updates"
            backgroundOn -> "Enabled · Service not confirmed"
            else -> "Off · Foreground collection while app is open"
        }
        refreshBatteryControls()
        refreshBatteryCollectionControls()
        val lastFocusedPackage = ForegroundAccessibilityState.lastPackage(this)
        accessibilityDetectionStatusText.text = when {
            accessibilityEnabled && accessibilityConnected -> "Active · ${lastFocusedPackage ?: "Waiting for first app"}"
            accessibilityEnabled -> "Enabled · Service not connected"
            else -> "Off"
        }
        accessibilityDetectionButton.text = if (accessibilityEnabled) "Manage Accessibility settings" else "Enable foreground detection"
        refreshFloatingTimerControls()
        refreshFloatingInfoWindowControls()
    }

    /**
     * Collects foreground UsageEvents on a worker thread. The service may collect at the same
     * time; UsageEventCollector's shared lock serializes both paths safely.
     */
    private fun collectUsageNow(
        refreshUiWhenDone: Boolean = UiAutoRefreshPrefs.isEnabled(this),
        targetPage: String? = null
    ) {
        if (!foregroundCollectionQueued.compareAndSet(false, true)) {
            if (refreshUiWhenDone) pendingManualRefreshPage = targetPage ?: currentPage
            return
        }
        try {
            foregroundCollectionExecutor.execute {
                var collected = false
                try {
                    // Re-read the collector after obtaining the shared lock. Backup/restore can
                    // replace the helper while a queued foreground collection is waiting.
                    collected = usageCollector.runExclusively { usageCollector.collect() }
                    if (BatteryTrackingPrefs.isEnabled(this@MainActivity)) {
                        BatteryStatsCollector.sampleAsync(applicationContext)
                    }
                } catch (_: Exception) {
                    // Keep the UI responsive; the collector records its own durable error status.
                } finally {
                    foregroundCollectionQueued.set(false)
                }
                val pendingPage = pendingManualRefreshPage
                pendingManualRefreshPage = null
                val refreshTarget = pendingPage ?: if (refreshUiWhenDone) targetPage else null
                uiHandler.post {
                    if (isDestroyed || isFinishing) return@post
                    if (collected) usageLastRefresh = System.currentTimeMillis()
                    if (activityResumed && collected && refreshTarget != null && currentPage == refreshTarget) {
                        refreshCurrentPageData()
                    } else if (activityResumed && collected && refreshTarget == null && refreshUiWhenDone) {
                        refreshCurrentPageData()
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            foregroundCollectionQueued.set(false)
        }
    }

    override fun onDestroy() {
        foregroundCollectionExecutor.shutdownNow()
        batteryHealthCalculationExecutor.shutdownNow()
        super.onDestroy()
    }

    /** Rebuilds the analytics content after an expansion/drill-down without jumping to the top. */
    private fun renderUsageAnalyticsPreservingScroll() {
        val previousScrollY = if (::usagePage.isInitialized) usagePage.scrollY else 0
        renderUsageAnalytics()
        if (::usagePage.isInitialized) usagePage.post { usagePage.scrollTo(0, previousScrollY) }
    }

    private fun renderUsageAnalytics() {
        if (!::usageStatsContainer.isInitialized || !::usageAppsContainer.isInitialized ||
            !::screenHistoryContainer.isInitialized) return
        usageStatsContainer.removeAllViews()
        usageAppsContainer.removeAllViews()
        screenHistoryContainer.removeAllViews()
        applyUsageSectionVisibility()
        usageMetricViews.clear()
        appDurationViews.clear()
        unattributedUsageView = null
        unattributedBatteryView = null
        val granted = usageCollector.hasUsageAccess()
        val accessibilityActive = ForegroundAccessibilityState.isAvailable(this)
        val refreshLabel = if (usageLastRefresh > 0L) SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(usageLastRefresh)) else "not yet"
        usageRefreshText.text = "Usage sync · $refreshLabel"

        if (!granted && !accessibilityActive) {
            usageStatsContainer.addView(messageCard("Tracking permission needed. Enable Usage Access or foreground detection in Service."))
            usageAppsContainer.addView(text("App usage unavailable.", 12, COLOR_MUTED, false))
            screenHistoryContainer.addView(messageCard("Screen history unavailable until tracking permission is enabled."))
            return
        }

        val now = System.currentTimeMillis()
        val totals = usageDb.screenTotals(now)
        val selectedRange = resolveScreenRange(now)
        val selectedSummary = usageDb.screenRangeSummary(
            selectedRange.startMillis,
            selectedRange.endExclusiveMillis,
            selectedRange.dayCount,
            now
        )
        addScreenRangeSummary(selectedRange, selectedSummary)

        val metricRow1 = horizontalRow()
        val metricRow2 = horizontalRow()
        val metricRow3 = horizontalRow()
        addUsageMetric(metricRow1, "Today", totals.today)
        addUsageMetric(metricRow1, "This week", totals.week)
        addUsageMetric(metricRow2, "This month", totals.month)
        addUsageMetric(metricRow2, "This year", totals.year)
        addUsageMetric(metricRow3, "Lifetime", totals.lifetime, fullWidth = true)
        usageStatsContainer.addView(metricRow1)
        usageStatsContainer.addView(metricRow2.withTop(7))
        usageStatsContainer.addView(metricRow3.withTop(7))
        addDailyScreenHistory(selectedRange, now)

        val rankingRange = resolveUsageRankingRange(now)
        usageRankingRangeLabel.text = rankingRangeLabel(rankingRange.first, rankingRange.second)
        val usageRankedApps = usageDb.appTotalsBetween(rankingRange.first, rankingRange.second, now)
        val allBatteryUsage = usageDb.batteryReconciliationBetween(rankingRange.first, rankingRange.second, now).apps
        val batteryByPackage = usageRankedApps.associate { app ->
            app.packageName to (allBatteryUsage[app.packageName]
                ?: UsageAnalyticsDb.AppBatteryUsage(0.0, 0, 0.0))
        }
        val apps = when {
            sortAppsByEnergy -> usageRankedApps.sortedWith(
                compareByDescending<UsageAnalyticsDb.AppTotal> { batteryByPackage[it.packageName]?.consumedJoules ?: 0.0 }
                    .thenByDescending { it.millis }
            )
            sortAppsByBattery -> usageRankedApps.sortedWith(
                compareByDescending<UsageAnalyticsDb.AppTotal> { batteryByPackage[it.packageName]?.consumedMah ?: 0.0 }
                    .thenByDescending { it.millis }
            )
            else -> usageRankedApps
        }
        appRankingSortButton.text = when {
            sortAppsByEnergy -> "Sort by foreground time"
            sortAppsByBattery -> "Sort by energy (Joules)"
            else -> "Sort by battery mAh"
        }
        val totalAppMillis = apps.sumOf { it.millis.coerceAtLeast(0L) }
        // Use the exact same selected calendar range as app ranking. Screen-on time is the
        // denominator for app shares; app durations are never normalized against each other.
        val rankingScreenOnMillis = usageDb.screenRangeSummary(
            rankingRange.first, rankingRange.second, 1, now
        ).totalMillis.coerceAtLeast(0L)
        val unattributedMillis = (rankingScreenOnMillis - totalAppMillis).coerceAtLeast(0L)
        val totalAttributedBatteryMah = batteryByPackage.values.sumOf { it.consumedMah.coerceAtLeast(0.0) }
        val totalAttributedJoules = batteryByPackage.values.sumOf { it.consumedJoules.coerceAtLeast(0.0) }
        val totalAttributionSamples = batteryByPackage.values.sumOf { it.sampleCount.coerceAtLeast(0) }
        val totalEnergySamples = batteryByPackage.values.sumOf { it.energySampleCount.coerceAtLeast(0) }
        val totalEnergyAttributionMillis = batteryByPackage.values.sumOf { it.energyAttributionMillis.coerceAtLeast(0L) }
        val energyPower = if (totalEnergySamples > 0 && totalEnergyAttributionMillis > 0L)
            formatBatteryAveragePower(totalAttributedJoules, totalEnergyAttributionMillis) else null
        val summary = card().apply { setPadding(dp(13), dp(11), dp(13), dp(11)) }
        summary.addView(text("${apps.size} apps recorded  •  ${formatUsageDuration(totalAppMillis)} combined foreground time", 12, COLOR_TEXT, true))
        if (totalAttributedBatteryMah > 0.0) {
            summary.addView(text("~${formatBatteryMah(totalAttributedBatteryMah)} mAh attributed across these apps", 11, COLOR_ACCENT_DARK, true).withTop(3))
        }
        if (totalEnergySamples > 0) {
            val energyCoverage = if (totalAttributionSamples > 0 && totalEnergySamples < totalAttributionSamples) " · partial energy coverage" else ""
            val powerText = energyPower?.let { " · $it average power" } ?: " · average power unavailable"
            summary.addView(text("~${formatBatteryEnergy(totalAttributedJoules)} app-attributed$powerText$energyCoverage", 11, COLOR_ACCENT_DARK, true).withTop(3))
        } else if (totalAttributedBatteryMah > 0.0) {
            summary.addView(text("App-attributed energy unavailable · waiting for valid voltage/current readings", 11, COLOR_MUTED, false).withTop(3))
        }
        usageAppsContainer.addView(summary.withBottom(7))

        val unattributedCard = card().apply { setPadding(dp(13), dp(10), dp(13), dp(10)) }
        val unattributedText = if (totalAppMillis <= rankingScreenOnMillis) {
            "Unattributed screen-on time  •  ${formatUsageDuration(unattributedMillis)}  ·  ${percentageOf(unattributedMillis, rankingScreenOnMillis)}%"
        } else {
            // Overlapping or inconsistent foreground intervals must not create a negative
            // unattributed duration or be silently clipped from individual app percentages.
            "App foreground total exceeds screen-on time by ${formatUsageDuration(totalAppMillis - rankingScreenOnMillis)}  •  check event overlap"
        }
        unattributedUsageView = text(unattributedText, 11, COLOR_ACCENT_DARK, true) as TextView
        unattributedCard.addView(unattributedUsageView!!)
        val batteryResidual = calculateUnattributedBattery(usageDb, rankingRange.first, rankingRange.second, now)
        lastUnattributedBatteryRefreshAt = now
        unattributedBatteryView = text(batteryResidual, 11, COLOR_ACCENT_DARK, true).withTop(5) as TextView
        unattributedCard.addView(unattributedBatteryView!!)
        usageAppsContainer.addView(unattributedCard.withBottom(8))

        if (apps.isEmpty()) {
            usageAppsContainer.addView(text("No app sessions in this period yet.", 13, COLOR_MUTED, false))
            return
        }

        val maxDuration = apps.maxOfOrNull { it.millis }?.coerceAtLeast(1L) ?: 1L
        val maxBatteryMah = apps.maxOfOrNull { batteryByPackage[it.packageName]?.consumedMah ?: 0.0 }?.coerceAtLeast(0.0001) ?: 0.0001
        val visibleAppCount = appRankingVisibleLimit.coerceAtLeast(INITIAL_USAGE_LIST_LIMIT).coerceAtMost(apps.size)
        apps.take(visibleAppCount).forEach { app ->
            val label = applicationLabel(app.packageName)
            val item = card().apply {
                setPadding(dp(11), dp(10), dp(11), dp(10))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    startActivity(Intent(this@MainActivity, AppUsageDetailActivity::class.java).apply {
                        putExtra(AppUsageDetailActivity.EXTRA_PACKAGE_NAME, app.packageName)
                        putExtra(AppUsageDetailActivity.EXTRA_PERIOD, selectedScreenPeriod)
                        putExtra(AppUsageDetailActivity.EXTRA_START_MILLIS, rankingRange.first)
                        putExtra(AppUsageDetailActivity.EXTRA_END_MILLIS, rankingRange.second)
                    })
                }
            }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val iconView = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(applicationIcon(app.packageName))
            }
            row.addView(iconView, LinearLayout.LayoutParams(dp(38), dp(38)))
            val nameColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(9), 0, dp(8), 0) }
            nameColumn.addView(text(label, 13, COLOR_TEXT, true))
            nameColumn.addView(text("${app.launches} foreground sessions", 10, COLOR_MUTED, false).withTop(2))
            row.addView(nameColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val durationView = text(formatAppUsageShare(app.millis, rankingScreenOnMillis), 12, COLOR_ACCENT_DARK, true)
            appDurationViews[app.packageName] = durationView
            row.addView(durationView)
            item.addView(row)
            val batteryUsage = batteryByPackage[app.packageName] ?: UsageAnalyticsDb.AppBatteryUsage(0.0, 0, 0.0)
            val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = when {
                    sortAppsByEnergy -> {
                        val maxEnergy = apps.maxOfOrNull { batteryByPackage[it.packageName]?.consumedJoules ?: 0.0 }?.coerceAtLeast(0.0001) ?: 0.0001
                        (((batteryUsage.consumedJoules / maxEnergy) * 100.0).roundToInt()).coerceIn(0, 100)
                    }
                    sortAppsByBattery -> ((batteryUsage.consumedMah / maxBatteryMah) * 100.0).roundToInt().coerceIn(0, 100)
                    else -> ((app.millis * 100L) / maxDuration).toInt().coerceIn(0, 100)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) progressTintList = android.content.res.ColorStateList.valueOf(COLOR_ACCENT)
            }
            item.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply { topMargin = dp(7) })
            val averageMa = formatBatteryAverageMa(batteryUsage.consumedMah, batteryUsage.batteryAttributionMillis)
            if (batteryUsage.consumedMah > 0.0) {
                val attributionText = if (batteryUsage.batteryAttributionMillis > 0L) {
                    "${formatUsageDuration(batteryUsage.batteryAttributionMillis)} on battery"
                } else {
                    "on-battery time unavailable for older records"
                }
                val averageText = averageMa?.let { "${it} mA average current" } ?: "average unavailable"
                val batterySummary = "~${formatBatteryMah(batteryUsage.consumedMah)} mAh  ·  $attributionText  ·  $averageText"
                item.addView(text(batterySummary, 10, COLOR_ACCENT_DARK, true).withTop(5))
                if (batteryUsage.energySampleCount > 0 && batteryUsage.consumedJoules > 0.0) {
                    val energyComplete = batteryUsage.energySampleCount >= batteryUsage.sampleCount
                    val averagePower = if (energyComplete) formatBatteryAveragePower(
                        batteryUsage.consumedJoules, batteryUsage.energyAttributionMillis
                    ) else null
                    val energyLine = "~${formatBatteryEnergy(batteryUsage.consumedJoules)} energy  ·  ${averagePower ?: "average power unavailable"}" +
                        if (energyComplete) "" else "  ·  partial energy coverage"
                    item.addView(text(energyLine, 10, COLOR_ACCENT_DARK, true).withTop(3))
                } else {
                    item.addView(text("Energy unavailable · valid voltage/current readings not yet available", 10, COLOR_MUTED, false).withTop(3))
                }
            } else {
                val batteryHint = when {
                    !BatteryTrackingPrefs.isEnabled(this) -> "Battery estimate off · enable it in Service"
                    else -> "Battery estimate is collecting its first samples"
                }
                item.addView(text(batteryHint, 9, COLOR_MUTED, false).withTop(5))
            }
            item.addView(text("Last used ${dateTime(app.lastUsed)}", 9, COLOR_MUTED, false).withTop(4))
            usageAppsContainer.addView(item.withBottom(7))
        }

        // Reveal ranked apps progressively so a large lifetime ranking cannot create an
        // unnecessarily large view hierarchy in one operation. The sort order is unchanged.
        if (apps.size > INITIAL_USAGE_LIST_LIMIT) {
            if (visibleAppCount < apps.size) {
                usageAppsContainer.addView(usageListActionButton("Show More") {
                    appRankingVisibleLimit = (visibleAppCount + USAGE_LIST_PAGE_SIZE).coerceAtMost(apps.size)
                    renderUsageAnalyticsPreservingScroll()
                })
            }
            if (appRankingVisibleLimit > INITIAL_USAGE_LIST_LIMIT) {
                usageAppsContainer.addView(usageListActionButton("Show Less") {
                    appRankingVisibleLimit = INITIAL_USAGE_LIST_LIMIT
                    renderUsageAnalyticsPreservingScroll()
                }.withBottom(7))
            }
        }

        usageAppsContainer.addView(sectionTitle("Recent app sessions").withTop(12))
        // Fetch one sentinel row beyond the display limit to know whether another page exists.
        // This avoids loading/rendering every raw session in a 365-day range at once.
        val requestedSessionCount = recentAppSessionsVisibleLimit.coerceAtLeast(INITIAL_USAGE_LIST_LIMIT)
        val recentSessions = usageDb.recentAppSessionsBetween(
            rankingRange.first,
            rankingRange.second,
            now,
            limit = requestedSessionCount + 1
        )
        val visibleSessions = recentSessions.take(requestedSessionCount)
        visibleSessions.forEach { session ->
            val appRow = card().apply { setPadding(dp(10), dp(8), dp(10), dp(8)) }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val iconView = ImageView(this).apply { setImageDrawable(applicationIcon(session.packageName)); scaleType = ImageView.ScaleType.FIT_CENTER }
            row.addView(iconView, LinearLayout.LayoutParams(dp(30), dp(30)))
            val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, 0, 0) }
            details.addView(text(applicationLabel(session.packageName), 12, COLOR_TEXT, true))
            val end = session.endedAt ?: System.currentTimeMillis()
            details.addView(text("${dateTime(session.startedAt)} – ${session.endedAt?.let { dateTime(it) } ?: "Active now"}  •  ${formatUsageDuration(end - session.startedAt)}", 10, COLOR_MUTED, false).withTop(3))
            row.addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            appRow.addView(row)
            usageAppsContainer.addView(appRow.withTop(6))
        }

        val hasMoreRecentSessions = recentSessions.size > requestedSessionCount
        if (hasMoreRecentSessions) {
            usageAppsContainer.addView(usageListActionButton("Show More") {
                recentAppSessionsVisibleLimit = requestedSessionCount + RECENT_SESSION_PAGE_SIZE
                renderUsageAnalyticsPreservingScroll()
            })
        }
        if (recentAppSessionsVisibleLimit > INITIAL_USAGE_LIST_LIMIT) {
            usageAppsContainer.addView(usageListActionButton("Show Less") {
                recentAppSessionsVisibleLimit = INITIAL_USAGE_LIST_LIMIT
                renderUsageAnalyticsPreservingScroll()
            }.withBottom(7))
        }
    }

    /** App ranking uses exactly the same filter and calendar boundaries as Screen Time. */
    private fun resolveUsageRankingRange(now: Long): Pair<Long, Long> {
        val zone = ZoneId.systemDefault()
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val startDate = when (selectedScreenPeriod) {
            "Today" -> today
            "This week" -> today.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.SATURDAY))
            "This month" -> today.withDayOfMonth(1)
            "This year" -> today.withDayOfYear(1)
            "Date range" -> customScreenStartDate ?: today
            else -> LocalDate.of(1970, 1, 1)
        }
        val endDate = when (selectedScreenPeriod) {
            "Date range" -> customScreenEndDate ?: startDate
            else -> today
        }
        val start = startDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = endDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return start to minOf(end, now + 1L)
    }

    private fun rankingRangeLabel(start: Long, endExclusive: Long): String {
        val formatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())
        val zone = ZoneId.systemDefault()
        val first = java.time.Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
        val last = java.time.Instant.ofEpochMilli((endExclusive - 1L).coerceAtLeast(start)).atZone(zone).toLocalDate()
        return when (selectedScreenPeriod) {
            "Date range" -> "Selected range: ${first.format(formatter)} – ${last.format(formatter)}"
            else -> "Showing app usage: $selectedScreenPeriod (${first.format(formatter)} – ${last.format(formatter)})"
        }
    }

    /** Opens the custom range selector from the Screen-on Time summary card. */
    private fun chooseScreenDateRange() {
        val today = LocalDate.now()
        val initialStart = customScreenStartDate ?: today.minusDays(6)
        val initialEnd = customScreenEndDate ?: today
        showScreenDatePicker(initialStart) { startDate ->
            showScreenDatePicker(maxOf(initialEnd, startDate), minimumDate = startDate) { endDate ->
                customScreenStartDate = startDate
                customScreenEndDate = endDate
                selectedScreenPeriod = "Date range"
                expandedScreenYear = null
                expandedScreenMonth = null
                expandedScreenDate = null
                renderUsageAnalytics()
            }
        }
    }

    private fun showScreenDatePicker(
        initialDate: LocalDate,
        minimumDate: LocalDate? = null,
        onPicked: (LocalDate) -> Unit
    ) {
        val zone = ZoneId.systemDefault()
        val picker = DatePickerDialog(
            this,
            { _, year, month, day -> onPicked(LocalDate.of(year, month + 1, day)) },
            initialDate.year,
            initialDate.monthValue - 1,
            initialDate.dayOfMonth
        )
        minimumDate?.let { picker.datePicker.minDate = it.atStartOfDay(zone).toInstant().toEpochMilli() }
        picker.datePicker.maxDate = System.currentTimeMillis()
        picker.show()
    }

    private fun resolveScreenRange(now: Long): ResolvedScreenRange {
        val zone = ZoneId.systemDefault()
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val firstTrackedDate = if (selectedScreenPeriod == "Lifetime") {
            usageDb.firstScreenStart()?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        } else null
        val (startDate, endDate, label) = when (selectedScreenPeriod) {
            "This week" -> {
                val start = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.SATURDAY))
                Triple(start, today, "This week · ${formatScreenDate(start)} – ${formatScreenDate(today)}")
            }
            "This month" -> {
                val start = today.withDayOfMonth(1)
                Triple(start, today, "This month · ${formatScreenDate(start)} – ${formatScreenDate(today)}")
            }
            "This year" -> {
                val start = today.withDayOfYear(1)
                Triple(start, today, "This year · ${formatScreenDate(start)} – ${formatScreenDate(today)}")
            }
            "Lifetime" -> {
                val start = firstTrackedDate ?: today
                Triple(start, today, "Lifetime · Since ${formatScreenDate(start)}")
            }
            "Date range" -> {
                val start = customScreenStartDate ?: today
                val end = customScreenEndDate ?: start
                Triple(start, end, "${formatScreenDate(start)} – ${formatScreenDate(end)}")
            }
            else -> Triple(today, today, "Today · ${formatScreenDate(today)}")
        }
        val startMillis = startDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val endExclusive = endDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val days = (ChronoUnit.DAYS.between(startDate, endDate) + 1L).coerceAtLeast(1L).toInt()
        return ResolvedScreenRange(startMillis, endExclusive, days, label)
    }

    private fun formatScreenDate(date: LocalDate): String =
        date.format(DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.getDefault()))

    private fun addScreenRangeSummary(
        range: ResolvedScreenRange,
        summary: UsageAnalyticsDb.ScreenRangeSummary
    ) {
        val rangeSelected = selectedScreenPeriod == "Date range"
        val overview = card().apply {
            setPadding(dp(14), dp(12), dp(14), dp(13))
            background = analyticsCardBackground(rangeSelected)
            isClickable = true
            isFocusable = true
            contentDescription = "Screen-on time summary. Tap to select or change a date range."
            setOnClickListener { chooseScreenDateRange() }
        }
        val headingRow = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        headingRow.addView(text("SCREEN-ON TIME", 10, COLOR_ACCENT, true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headingRow.addView(text(if (rangeSelected) "CHANGE RANGE  ›" else "SELECT DATE RANGE  ›", 9, COLOR_ACCENT_DARK, true))
        overview.addView(headingRow)
        screenSummaryPeriodView = text(range.label, 11, COLOR_MUTED, false).withTop(4) as TextView
        overview.addView(screenSummaryPeriodView)

        val values = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        val totalColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        totalColumn.addView(text("TOTAL", 10, COLOR_MUTED, true))
        screenSummaryTotalView = text(formatUsageDuration(summary.totalMillis), 23, COLOR_TEXT, true).withTop(3) as TextView
        totalColumn.addView(screenSummaryTotalView)
        values.addView(totalColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))

        val averageColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        averageColumn.addView(text("DAILY AVERAGE", 10, COLOR_MUTED, true))
        screenSummaryAverageView = text(formatUsageDuration(summary.dailyAverageMillis), 18, COLOR_ACCENT_DARK, true).withTop(5) as TextView
        averageColumn.addView(screenSummaryAverageView)
        values.addView(averageColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        overview.addView(values.withTop(12))
        overview.addView(text("Average across ${summary.dayCount} ${if (summary.dayCount == 1) "day" else "days"}", 10, COLOR_MUTED, false).withTop(5))
        usageStatsContainer.addView(overview.withBottom(9))
    }

    private enum class ScreenHistoryLevel { YEARS, MONTHS, DAYS, HOURS }

    /**
     * Builds only the current level of the Screen History hierarchy. Long date ranges never
     * materialize thousands of daily rows: a year or month is expanded only after a tap.
     */
    private fun addDailyScreenHistory(range: ResolvedScreenRange, now: Long) {
        screenDailyValueViews.clear()
        screenMonthValueViews.clear()
        screenYearValueViews.clear()

        val zone = ZoneId.systemDefault()
        val firstDate = java.time.Instant.ofEpochMilli(range.startMillis).atZone(zone).toLocalDate()
        val lastDate = java.time.Instant.ofEpochMilli((range.endExclusiveMillis - 1L).coerceAtLeast(range.startMillis))
            .atZone(zone).toLocalDate()
        val inclusiveDays = (ChronoUnit.DAYS.between(firstDate, lastDate) + 1L).coerceAtLeast(1L)
        val monthCount = ChronoUnit.MONTHS.between(YearMonth.from(firstDate), YearMonth.from(lastDate)) + 1L

        val rootLevel = when {
            selectedScreenPeriod == "Today" -> ScreenHistoryLevel.HOURS
            selectedScreenPeriod == "This year" -> ScreenHistoryLevel.MONTHS
            inclusiveDays <= 1L -> ScreenHistoryLevel.HOURS
            firstDate.year != lastDate.year || inclusiveDays > 366L -> ScreenHistoryLevel.YEARS
            monthCount > 1L -> ScreenHistoryLevel.MONTHS
            else -> ScreenHistoryLevel.DAYS
        }

        val historyCard = card().apply { setPadding(dp(13), dp(12), dp(13), dp(12)) }
        val selectedDate = expandedScreenDate ?: if (rootLevel == ScreenHistoryLevel.HOURS) firstDate else null

        fun addBack(label: String, action: () -> Unit) {
            val back = text("‹  $label", 11, COLOR_ACCENT_DARK, true).apply {
                setPadding(0, dp(4), dp(8), dp(10))
                isClickable = true
                isFocusable = true
                setOnClickListener { action() }
            }
            historyCard.addView(back)
        }

        fun statusValue(totalMillis: Long): String =
            if (totalMillis > 0L) formatUsageDuration(totalMillis) else "No recorded time"

        fun addPeriodRow(
            title: String,
            totalMillis: Long,
            onClick: (() -> Unit)? = null,
            indent: Int = 0
        ): TextView {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(indent), dp(9), 0, dp(9))
                if (onClick != null) {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onClick() }
                }
            }
            row.addView(text(title, 12, COLOR_TEXT, true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val value = text(statusValue(totalMillis), 12,
                if (totalMillis > 0L) COLOR_ACCENT_DARK else COLOR_MUTED, true)
            row.addView(value)
            historyCard.addView(row)
            return value
        }

        fun clippedMillis(startDate: LocalDate, endDateExclusive: LocalDate): Pair<Long, Long> {
            val start = maxOf(startDate, firstDate).atStartOfDay(zone).toInstant().toEpochMilli()
            val end = minOf(endDateExclusive.minusDays(1L), lastDate).plusDays(1L)
                .atStartOfDay(zone).toInstant().toEpochMilli()
            return start to maxOf(start, end)
        }

        when {
            selectedDate != null -> {
                historyCard.addView(text("HOURLY SCREEN-TIME HISTORY", 10, COLOR_ACCENT, true))
                historyCard.addView(text(
                    selectedDate.format(DateTimeFormatter.ofPattern("EEEE, dd MMMM yyyy", Locale.getDefault())),
                    12, COLOR_TEXT, true
                ).withTop(5))
                if (expandedScreenDate != null) {
                    addBack("Back to days") { expandedScreenDate = null; renderUsageAnalyticsPreservingScroll() }
                }
                val hours = usageDb.hourlyActivityForDate(selectedDate, now)
                val legacyScreenMillis = usageDb.legacyDailySummaryForDate(selectedDate).screenMillis
                if (legacyScreenMillis > 0L) {
                    historyCard.addView(text(
                        "Legacy daily-only data · hourly detail unavailable",
                        10, COLOR_MUTED, false
                    ).withBottom(7))
                }
                if (hours.isEmpty()) {
                    historyCard.addView(text("No hourly records are available for this date.", 12, COLOR_MUTED, false).withTop(10))
                } else {
                    hours.forEachIndexed { index, item ->
                        val local = java.time.Instant.ofEpochMilli(item.hourStart).atZone(zone)
                        val hourTitle = hourLabel(local.hour)
                        val note = when {
                            item.screenMillis > 0L -> "Recorded screen-on time"
                            item.status == "FUTURE" -> "This hour has not started"
                            else -> "No screen-on time recorded"
                        }
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(8), dp(8), dp(2), dp(8))
                        }
                        val top = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
                        top.addView(text(hourTitle, 12, COLOR_TEXT, true),
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        top.addView(text(
                            if (item.status == "FUTURE") "Not started" else statusValue(item.screenMillis),
                            12, if (item.screenMillis > 0L) COLOR_ACCENT_DARK else COLOR_MUTED, true
                        ))
                        row.addView(top)
                        row.addView(text(note, 10, COLOR_MUTED, false).withTop(3))
                        historyCard.addView(row)
                        if (index < hours.lastIndex) historyCard.addView(View(this).apply { setBackgroundColor(COLOR_BORDER) },
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
                    }
                }
            }

            expandedScreenMonth != null -> {
                val month = expandedScreenMonth!!
                historyCard.addView(text("DAILY SCREEN-TIME HISTORY", 10, COLOR_ACCENT, true))
                historyCard.addView(text(month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())), 12, COLOR_TEXT, true).withTop(5))
                addBack(if (expandedScreenYear != null) "Back to months" else "Back to period overview") {
                    expandedScreenMonth = null
                    renderUsageAnalyticsPreservingScroll()
                }
                val monthFirst = maxOf(month.atDay(1), firstDate)
                val monthLast = minOf(month.atEndOfMonth(), lastDate)
                if (monthLast.isBefore(monthFirst)) {
                    historyCard.addView(text("No dates from this month are included in the selected range.", 11, COLOR_MUTED, false).withTop(10))
                } else {
                    val totals = usageDb.dailyScreenTotals(monthFirst, monthLast, now).associateBy { it.date }
                    var date = monthLast
                    while (!date.isBefore(monthFirst)) {
                        val rowDate = date
                        val total = totals[rowDate]?.totalMillis ?: 0L
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(8), dp(8), 0, dp(8))
                            isClickable = true
                            isFocusable = true
                            setOnClickListener {
                                expandedScreenDate = rowDate
                                renderUsageAnalyticsPreservingScroll()
                            }
                        }
                        row.addView(text(rowDate.format(DateTimeFormatter.ofPattern("EEE, dd MMM yyyy", Locale.getDefault())),
                            11, COLOR_TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        val value = text(statusValue(total), 11,
                            if (total > 0L) COLOR_ACCENT_DARK else COLOR_MUTED, true)
                        screenDailyValueViews[rowDate] = value
                        row.addView(value)
                        historyCard.addView(row)
                        date = date.minusDays(1L)
                    }
                }
            }

            expandedScreenYear != null -> {
                val year = expandedScreenYear!!
                historyCard.addView(text("MONTHLY SCREEN-TIME HISTORY", 10, COLOR_ACCENT, true))
                historyCard.addView(text(year.toString(), 12, COLOR_TEXT, true).withTop(5))
                addBack("Back to years") { expandedScreenYear = null; renderUsageAnalyticsPreservingScroll() }
                for (monthNumber in 12 downTo 1) {
                    val month = YearMonth.of(year, monthNumber)
                    val bounds = clippedMillis(month.atDay(1), month.plusMonths(1).atDay(1))
                    if (bounds.second <= bounds.first) continue
                    val summary = usageDb.screenRangeSummary(bounds.first, bounds.second,
                        ChronoUnit.DAYS.between(Instant.ofEpochMilli(bounds.first).atZone(zone).toLocalDate(),
                            Instant.ofEpochMilli(bounds.second - 1L).atZone(zone).toLocalDate()).toInt() + 1, now)
                    val value = addPeriodRow(month.format(DateTimeFormatter.ofPattern("MMMM", Locale.getDefault())),
                        summary.totalMillis, {
                            expandedScreenMonth = month
                            renderUsageAnalyticsPreservingScroll()
                        })
                    screenMonthValueViews[month] = value
                }
            }

            else -> when (rootLevel) {
                ScreenHistoryLevel.YEARS -> {
                    historyCard.addView(text("YEARLY SCREEN-TIME HISTORY", 10, COLOR_ACCENT, true))
                        for (year in lastDate.year downTo firstDate.year) {
                        val yearStart = LocalDate.of(year, 1, 1)
                        val bounds = clippedMillis(yearStart, yearStart.plusYears(1))
                        if (bounds.second <= bounds.first) continue
                        val days = ChronoUnit.DAYS.between(Instant.ofEpochMilli(bounds.first).atZone(zone).toLocalDate(),
                            Instant.ofEpochMilli(bounds.second - 1L).atZone(zone).toLocalDate()).toInt() + 1
                        val summary = usageDb.screenRangeSummary(bounds.first, bounds.second, days, now)
                        val value = addPeriodRow(year.toString(), summary.totalMillis, {
                            expandedScreenYear = year
                            renderUsageAnalyticsPreservingScroll()
                        })
                        screenYearValueViews[year] = value
                    }
                }

                ScreenHistoryLevel.MONTHS -> {
                    historyCard.addView(text("MONTHLY SCREEN-TIME HISTORY", 10, COLOR_ACCENT, true))
                    var month = YearMonth.from(lastDate)
                    val firstMonth = YearMonth.from(firstDate)
                    while (!month.isBefore(firstMonth)) {
                        val rowMonth = month
                        val bounds = clippedMillis(rowMonth.atDay(1), rowMonth.plusMonths(1).atDay(1))
                        if (bounds.second > bounds.first) {
                            val days = ChronoUnit.DAYS.between(Instant.ofEpochMilli(bounds.first).atZone(zone).toLocalDate(),
                                Instant.ofEpochMilli(bounds.second - 1L).atZone(zone).toLocalDate()).toInt() + 1
                            val summary = usageDb.screenRangeSummary(bounds.first, bounds.second, days, now)
                            val value = addPeriodRow(rowMonth.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())),
                                summary.totalMillis, {
                                    expandedScreenMonth = rowMonth
                                    renderUsageAnalyticsPreservingScroll()
                                })
                            screenMonthValueViews[rowMonth] = value
                        }
                        month = month.minusMonths(1L)
                    }
                }

                ScreenHistoryLevel.DAYS -> {
                    historyCard.addView(text("DAILY SCREEN-TIME HISTORY", 10, COLOR_ACCENT, true))
                    val totals = usageDb.dailyScreenTotals(firstDate, lastDate, now).associateBy { it.date }
                    val dates = mutableListOf<LocalDate>()
                    var dateCursor = if (selectedScreenPeriod == "This week") firstDate else lastDate
                    val dateLimit = if (selectedScreenPeriod == "This week") lastDate else firstDate
                    while (if (selectedScreenPeriod == "This week") !dateCursor.isAfter(dateLimit) else !dateCursor.isBefore(dateLimit)) {
                        dates += dateCursor
                        dateCursor = if (selectedScreenPeriod == "This week") dateCursor.plusDays(1L) else dateCursor.minusDays(1L)
                    }
                    dates.forEachIndexed { index, date ->
                        val total = totals[date]?.totalMillis ?: 0L
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, dp(9), 0, dp(9))
                            isClickable = true
                            isFocusable = true
                            setOnClickListener {
                                expandedScreenDate = date
                                renderUsageAnalyticsPreservingScroll()
                            }
                        }
                        val dateColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                        dateColumn.addView(text(date.format(DateTimeFormatter.ofPattern("EEEE", Locale.getDefault())), 12, COLOR_TEXT, true))
                        dateColumn.addView(text(date.format(DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.getDefault())), 10, COLOR_MUTED, false).withTop(2))
                        row.addView(dateColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        val value = text(statusValue(total), 12,
                            if (total > 0L) COLOR_ACCENT_DARK else COLOR_MUTED, true)
                        screenDailyValueViews[date] = value
                        row.addView(value)
                        historyCard.addView(row)
                        if (index < dates.lastIndex) historyCard.addView(View(this).apply { setBackgroundColor(COLOR_BORDER) },
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
                    }
                }

                ScreenHistoryLevel.HOURS -> Unit
            }
        }
        screenHistoryContainer.addView(historyCard.withTop(2))
    }

    private fun addUsageMetric(parent: LinearLayout, label: String, value: Long, fullWidth: Boolean = false) {
        val selected = selectedScreenPeriod == label
        val tile = card().apply {
            setPadding(dp(12), dp(10), dp(10), dp(10))
            background = analyticsCardBackground(selected)
            isClickable = true
            isFocusable = true
            contentDescription = "$label screen time: ${formatUsageDuration(value)}. ${if (selected) "Currently selected filter." else "Tap to filter screen time and app usage."}"
            setOnClickListener {
                selectedScreenPeriod = label
                customScreenStartDate = null
                customScreenEndDate = null
                expandedScreenYear = null
                expandedScreenMonth = null
                expandedScreenDate = null
                renderUsageAnalyticsPreservingScroll()
            }
        }
        val titleRow = horizontalRow().apply { gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(text(label, 11, if (selected) COLOR_ACCENT_DARK else COLOR_MUTED, selected),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (selected) titleRow.addView(text("✓", 12, COLOR_ACCENT_DARK, true))
        tile.addView(titleRow)
        val valueView = text(formatUsageDuration(value), 19, COLOR_TEXT, true).withTop(5) as TextView
        usageMetricViews[label] = valueView
        tile.addView(valueView)
        val params = if (fullWidth) LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) else LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        if (!fullWidth) params.marginEnd = dp(7)
        parent.addView(tile, params)
    }

    private fun analyticsCardBackground(selected: Boolean): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(COLOR_SURFACE, Color.rgb(13, 22, 35))).apply {
            cornerRadius = dp(19).toFloat()
            setStroke(dp(if (selected) 2 else 1), if (selected) COLOR_ACCENT else COLOR_BORDER)
        }

    private fun syncUiAutoRefreshSchedulers() {
        startUsageSecondRefreshIfVisible()
        startHourlySecondRefreshIfVisible()
        startUsbDurationSecondRefreshIfVisible()
    }

    private fun startUsageSecondRefreshIfVisible() {
        uiHandler.removeCallbacks(usageSecondRefresh)
        if (activityResumed && UiAutoRefreshPrefs.isEnabled(this) && currentPage == PAGE_USAGE) {
            uiHandler.postDelayed(usageSecondRefresh, DURATION_LABEL_REFRESH_MS)
        }
    }

    private fun startHourlySecondRefreshIfVisible() {
        uiHandler.removeCallbacks(hourlySecondRefresh)
        if (activityResumed && UiAutoRefreshPrefs.isEnabled(this) && currentPage == PAGE_24H) {
            uiHandler.postDelayed(hourlySecondRefresh, LIVE_ANALYTICS_REFRESH_MS)
        }
    }

    /** Recalculate visible totals from stored millisecond timestamps without rebuilding cards or querying UsageEvents. */
    private fun updateUsageDurationLabels() {
        if (!usageCollector.hasUsageAccess() && !ForegroundAccessibilityState.isAvailable(this)) return
        val now = System.currentTimeMillis()
        val totals = usageDb.screenTotals(now)
        usageMetricViews["Today"]?.text = formatUsageDuration(totals.today)
        usageMetricViews["This week"]?.text = formatUsageDuration(totals.week)
        usageMetricViews["This month"]?.text = formatUsageDuration(totals.month)
        usageMetricViews["This year"]?.text = formatUsageDuration(totals.year)
        usageMetricViews["Lifetime"]?.text = formatUsageDuration(totals.lifetime)

        if (::screenSummaryTotalView.isInitialized && ::screenSummaryAverageView.isInitialized) {
            val today = LocalDate.now()
            fun liveScreenValue(totalMillis: Long): String =
                if (totalMillis > 0L) formatUsageDuration(totalMillis) else "No recorded time"
            screenDailyValueViews[today]?.let {
                val zone = ZoneId.systemDefault()
                val dayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
                val nextDayStart = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val todaySummary = usageDb.screenRangeSummary(dayStart, nextDayStart, 1, now)
                it.text = liveScreenValue(todaySummary.totalMillis)
            }
            screenMonthValueViews[YearMonth.from(today)]?.let {
                val zone = ZoneId.systemDefault()
                val month = YearMonth.from(today)
                val monthStart = month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val monthEnd = month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val monthSummary = usageDb.screenRangeSummary(monthStart, monthEnd, month.lengthOfMonth(), now)
                it.text = liveScreenValue(monthSummary.totalMillis)
            }
            screenYearValueViews[today.year]?.let {
                val zone = ZoneId.systemDefault()
                val yearStart = LocalDate.of(today.year, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
                val yearEnd = LocalDate.of(today.year + 1, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
                val yearSummary = usageDb.screenRangeSummary(yearStart, minOf(yearEnd, now + 1L), today.dayOfYear, now)
                it.text = liveScreenValue(yearSummary.totalMillis)
            }
            val range = resolveScreenRange(now)
            val summary = usageDb.screenRangeSummary(range.startMillis, range.endExclusiveMillis, range.dayCount, now)
            screenSummaryPeriodView.text = range.label
            screenSummaryTotalView.text = formatUsageDuration(summary.totalMillis)
            screenSummaryAverageView.text = formatUsageDuration(summary.dailyAverageMillis)
        }

        val rankingRange = resolveUsageRankingRange(now)
        val appTotals = usageDb.appTotalsBetween(rankingRange.first, rankingRange.second, now)
        val totalAppMillis = appTotals.sumOf { it.millis.coerceAtLeast(0L) }
        val rankingScreenOnMillis = usageDb.screenRangeSummary(
            rankingRange.first, rankingRange.second, 1, now
        ).totalMillis.coerceAtLeast(0L)
        appTotals.forEach { app ->
            appDurationViews[app.packageName]?.text = formatAppUsageShare(app.millis, rankingScreenOnMillis)
        }
        val unattributedMillis = (rankingScreenOnMillis - totalAppMillis).coerceAtLeast(0L)
        unattributedUsageView?.text = if (totalAppMillis <= rankingScreenOnMillis) {
            "Unattributed screen-on time  •  ${formatUsageDuration(unattributedMillis)}  ·  ${percentageOf(unattributedMillis, rankingScreenOnMillis)}%"
        } else {
            "App foreground total exceeds screen-on time by ${formatUsageDuration(totalAppMillis - rankingScreenOnMillis)}  •  check event overlap"
        }
        if (now - lastUnattributedBatteryRefreshAt >= UNATTRIBUTED_BATTERY_REFRESH_INTERVAL_MS ||
            lastUnattributedBatteryRefreshAt == 0L) {
            unattributedBatteryView?.text = calculateUnattributedBattery(
                usageDb, rankingRange.first, rankingRange.second, now
            )
            lastUnattributedBatteryRefreshAt = now
        }
    }

    /** Reports the measured device remainder and preserved estimates without matching device samples. */
    private fun calculateUnattributedBattery(
        db: UsageAnalyticsDb,
        rangeStart: Long,
        rangeEnd: Long,
        now: Long
    ): String {
        val battery = db.batteryReconciliationBetween(rangeStart, rangeEnd, now)
        val mahLine = if (battery.deviceSampleCount <= 0) {
            if (battery.unmatchedLegacyAppMah > 0.0001)
                "Unallocated device discharge  •  unavailable · legacy/unmatched app estimates ${formatBatteryMah(battery.unmatchedLegacyAppMah)} mAh"
            else "Unallocated device discharge  •  unavailable until matched device samples are collected"
        } else {
            val legacy = if (battery.unmatchedLegacyAppMah > 0.0001)
                " · legacy/unmatched app estimates ${formatBatteryMah(battery.unmatchedLegacyAppMah)} mAh" else ""
            val adjusted = if (battery.adjustedOverAttributionMah > 0.0001)
                " · historical over-allocation adjusted ${formatBatteryMah(battery.adjustedOverAttributionMah)} mAh" else ""
            "Unallocated device discharge  •  ~${formatBatteryMah(battery.unallocatedDeviceMah)} mAh$legacy$adjusted"
        }
        val energyLine = if (battery.deviceEnergySampleCount > 0) {
            val coverage = if (battery.deviceEnergySampleCount < battery.deviceSampleCount) " · partial coverage" else ""
            val legacy = when {
                battery.unmatchedLegacyAppJoules > 0.0 -> " · unmatched ${formatBatteryEnergy(battery.unmatchedLegacyAppJoules)}"
                battery.unmatchedLegacyAppMah > 0.0001 -> " · legacy mAh-only app records have no reconstructable Joules"
                else -> ""
            }
            "Unallocated device energy  •  ~${formatBatteryEnergy(battery.unallocatedDeviceJoules)}$coverage$legacy"
        } else "Unallocated device energy  •  unavailable until valid voltage/current samples are collected"
        return "$mahLine\n$energyLine"
    }

    /** Share of total screen-on duration for each app in the selected period. */
    private fun formatAppUsageShare(appMillis: Long, screenOnMillis: Long): String {
        val share = percentageOf(appMillis.coerceAtLeast(0L), screenOnMillis)
        return "${formatUsageDuration(appMillis)}  ·  $share%"
    }

    private fun percentageOf(partMillis: Long, wholeMillis: Long): String {
        if (wholeMillis <= 0L) return "0.0"
        val percentage = (partMillis.coerceAtLeast(0L).toDouble() / wholeMillis.toDouble()) * 100.0
        return String.format(Locale.getDefault(), "%.1f", percentage.coerceAtLeast(0.0))
    }

    private fun messageCard(message: String): View = card().apply {
        setPadding(dp(13), dp(12), dp(13), dp(12))
        addView(text(message, 12, COLOR_MUTED, false))
    }

    private fun applicationLabel(packageName: String): String = appLabelCache.getOrPut(packageName) {
        try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString() }
        catch (_: Exception) { packageName }
    }

    private fun applicationIcon(packageName: String): Drawable? {
        val state = appIconCache.getOrPut(packageName) {
            try { packageManager.getApplicationIcon(packageName).constantState }
            catch (_: Exception) { packageManager.defaultActivityIcon.constantState }
        }
        return state?.newDrawable(resources)?.mutate() ?: packageManager.defaultActivityIcon
    }

    private fun renderDeviceSummaries() {
        val summaries = database.getDeviceSummaries()
        val newOptions = listOf("all" to "All USB devices (history)") + summaries.map {
            it.deviceKey to "${it.label}  (${hex(it.vendorId)}:${hex(it.productId)})  ·  ${deviceIdentityTag(it.deviceKey)}"
        }
        if (newOptions != filterOptions) {
            filterOptions = newOptions
            val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, filterOptions.map { it.second })
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            deviceFilterSpinner.adapter = adapter
            val selectedIndex = filterOptions.indexOfFirst { it.first == selectedFilterKey }.let { if (it < 0) 0 else it }
            deviceFilterSpinner.setSelection(selectedIndex, false)
        }
        if (selectedFilterKey != "all" && summaries.none { it.deviceKey == selectedFilterKey }) {
            selectedFilterKey = "all"
            deviceFilterSpinner.setSelection(0, false)
        }

        renderSelectedDeviceDuration(summaries)
        deviceContainer.removeAllViews()
        if (summaries.isEmpty()) {
            deviceContainer.addView(text("No USB host peripherals recorded yet.", 12, COLOR_MUTED, false))
            return
        }
        summaries.forEach { device ->
            val item = card().apply {
                setPadding(dp(12), dp(10), dp(12), dp(10))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    selectedFilterKey = device.deviceKey
                    val index = filterOptions.indexOfFirst { it.first == selectedFilterKey }
                    if (index >= 0) deviceFilterSpinner.setSelection(index)
                    renderSelectedDeviceDuration(summaries)
                    renderHistory()
                }
            }
            val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            titleRow.addView(text(device.label, 13, COLOR_TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            titleRow.addView(text("${device.lifetime} insertions", 11, COLOR_ACCENT_DARK, true))
            item.addView(titleRow)
            item.addView(text("Today ${device.today}  •  Week ${device.week}  •  Month ${device.month}  •  Lifetime ${device.lifetime}", 10, COLOR_MUTED, false).withTop(4))
            val identityType = if (device.deviceKey.startsWith("serial|")) "Serial-based identity" else "USB port/path identity"
            item.addView(text("VID ${hex(device.vendorId)} / PID ${hex(device.productId)}  •  $identityType  •  Connected now: ${device.currentlyConnected}", 9, COLOR_MUTED, false).withTop(3))
            deviceContainer.addView(item.withBottom(6))
        }
    }

    private fun renderSelectedDeviceDuration(summaries: List<DeviceSummary>) {
        deviceDurationContainer.removeAllViews()
        deviceDurationStatusView = null
        deviceTodayDurationView = null
        deviceMonthDurationView = null
        deviceLifetimeDurationView = null
        if (selectedFilterKey == "all") {
            val prompt = card().apply { setPadding(dp(12), dp(10), dp(12), dp(10)) }
            prompt.addView(text("USB DEVICE CONNECTION TIME", 10, COLOR_ACCENT, true))
            prompt.addView(text("Select a device above.", 11, COLOR_MUTED, false).withTop(5))
            deviceDurationContainer.addView(prompt)
            return
        }
        val device = summaries.firstOrNull { it.deviceKey == selectedFilterKey } ?: return
        val stats = try { database.getDeviceDurationStats(device.deviceKey) } catch (_: Exception) {
            deviceDurationContainer.addView(messageCard("Connection-time totals are temporarily unavailable. Existing USB history has not been changed."))
            return
        }
        val panel = card().apply { setPadding(dp(13), dp(12), dp(13), dp(12)) }
        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(text("USB DEVICE CONNECTION TIME", 10, COLOR_ACCENT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        deviceDurationStatusView = text(
            if (stats.currentlyConnected) "CONNECTED NOW" else "DISCONNECTED",
            9, if (stats.currentlyConnected) COLOR_GREEN else COLOR_MUTED, true
        )
        titleRow.addView(deviceDurationStatusView)
        panel.addView(titleRow)
        panel.addView(text("${device.label}  ·  ${hex(device.vendorId)}:${hex(device.productId)}  ·  ${deviceIdentityTag(device.deviceKey)}", 11, COLOR_MUTED, false).withTop(4))

        val metrics = horizontalRow().apply { gravity = Gravity.TOP }
        fun metric(title: String, value: Long, bind: (TextView) -> Unit): LinearLayout {
            val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            column.addView(text(title.uppercase(Locale.getDefault()), 9, COLOR_MUTED, true))
            val valueView = text(UsbDatabase.formatDuration(value), 16, COLOR_TEXT, true)
            bind(valueView)
            column.addView(valueView.withTop(5))
            return column
        }
        metrics.addView(metric("Today", stats.todayMillis) { deviceTodayDurationView = it }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        metrics.addView(metric("This month", stats.monthMillis) { deviceMonthDurationView = it }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        metrics.addView(metric("Lifetime", stats.lifetimeMillis) { deviceLifetimeDurationView = it }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        panel.addView(metrics.withTop(12))

        if (!device.deviceKey.startsWith("serial|")) {
        }
        deviceDurationContainer.addView(panel)
    }

    private fun startUsbDurationSecondRefreshIfVisible() {
        uiHandler.removeCallbacks(usbDurationSecondRefresh)
        if (activityResumed && UiAutoRefreshPrefs.isEnabled(this) && currentPage == PAGE_USB) {
            uiHandler.postDelayed(usbDurationSecondRefresh, DURATION_LABEL_REFRESH_MS)
        }
    }

    /** Updates only the selected device's duration labels; the rest of the USB page is untouched. */
    private fun updateSelectedDeviceDurationLabels() {
        if (selectedFilterKey == "all" || !::database.isInitialized) return
        if (deviceDurationStatusView == null || deviceTodayDurationView == null ||
            deviceMonthDurationView == null || deviceLifetimeDurationView == null) return
        val stats = database.getDeviceDurationStats(selectedFilterKey, System.currentTimeMillis())
        deviceDurationStatusView?.apply {
            text = if (stats.currentlyConnected) "CONNECTED NOW" else "DISCONNECTED"
            setTextColor(if (stats.currentlyConnected) COLOR_GREEN else COLOR_MUTED)
        }
        deviceTodayDurationView?.text = UsbDatabase.formatDuration(stats.todayMillis)
        deviceMonthDurationView?.text = UsbDatabase.formatDuration(stats.monthMillis)
        deviceLifetimeDurationView?.text = UsbDatabase.formatDuration(stats.lifetimeMillis)
    }

    private fun deviceIdentityTag(deviceKey: String): String {
        val type = if (deviceKey.startsWith("serial|")) "Serial" else "Port"
        val shortHash = Integer.toHexString(deviceKey.hashCode()).uppercase(Locale.US).takeLast(4).padStart(4, '0')
        return "$type ID $shortHash"
    }

    private fun renderChargingSummary() {
        chargingContainer.removeAllViews()
        val stats = database.getPowerStats()
        val summary = card().apply { setPadding(dp(12), dp(11), dp(12), dp(11)) }
        summary.addView(text("${stats.lifetime} lifetime charging sessions", 13, COLOR_TEXT, true))
        summary.addView(text("Today ${stats.today}  •  Week ${stats.week}  •  Month ${stats.month}  •  Lifetime ${stats.lifetime}", 10, COLOR_MUTED, false).withTop(4))
        summary.addView(text("USB ${stats.usb}  •  AC ${stats.ac}  •  Wireless ${stats.wireless}  •  Other ${stats.other}", 10, COLOR_MUTED, false).withTop(4))
        summary.addView(text(if (stats.currentlyConnected) "A power source is connected now." else "No power source currently connected.", 10, COLOR_ACCENT_DARK, false).withTop(4))
        chargingContainer.addView(summary)
        val recent = database.getRecentPowerSessions(4)
        if (recent.isNotEmpty()) {
            val history = card().apply { setPadding(dp(12), dp(10), dp(12), dp(10)) }
            history.addView(text("Recent charging sessions", 12, COLOR_TEXT, true))
            recent.forEach { session ->
                val state = if (session.disconnectedAt == null) "CONNECTED" else "DISCONNECTED"
                val ending = session.disconnectedAt?.let { " • Ended ${dateTime(it)}" } ?: " • Still connected"
                val estimated = if (session.estimated) " • estimated" else ""
                history.addView(text("${session.sourceType} — $state", 11, COLOR_TEXT, true).withTop(6))
                history.addView(text("${dateTime(session.connectedAt)}$ending$estimated", 10, COLOR_MUTED, false).withTop(2))
            }
            chargingContainer.addView(history.withTop(6))
        }
    }

    private fun renderActiveDevices() {
        activeContainer.removeAllViews()
        val active = database.getOpenSessions()
        if (active.isEmpty()) activeContainer.addView(text("No USB host devices detected.", 12, COLOR_MUTED, false))
        else active.forEach { session ->
            val line = card().apply { setPadding(dp(12), dp(9), dp(12), dp(9)) }
            line.addView(text(session.label, 13, COLOR_TEXT, true))
            line.addView(text("VID ${hex(session.vendorId)}  •  PID ${hex(session.productId)}  •  Connected ${relativeDuration(session.connectedAt)}", 10, COLOR_MUTED, false).withTop(3))
            activeContainer.addView(line.withBottom(6))
        }
    }

    private fun renderHistory() {
        if (!::historyContainer.isInitialized) return
        historyContainer.removeAllViews()
        val recent = if (selectedFilterKey == "all") {
            historyTitle.text = "Recent USB connection history"
            database.getRecentSessions(18)
        } else {
            val device = database.getDeviceSummaries().firstOrNull { it.deviceKey == selectedFilterKey }
            if (device == null) {
                historyTitle.text = "Recent USB connection history"
                database.getRecentSessions(18)
            } else {
                historyTitle.text = "History: ${device.label} · ${deviceIdentityTag(device.deviceKey)}"
                database.getRecentSessionsForDevice(device.deviceKey, 30)
            }
        }
        if (recent.isEmpty()) {
            historyContainer.addView(text(if (selectedFilterKey == "all") "Your USB connection history will appear here." else "No recorded insertions for this USB device yet.", 12, COLOR_MUTED, false))
            return
        }
        recent.forEach { session ->
            val item = card().apply { setPadding(dp(12), dp(9), dp(12), dp(9)) }
            val state = if (session.disconnectedAt == null) "CONNECTED" else "DISCONNECTED"
            val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            titleRow.addView(text(session.label, 13, COLOR_TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            titleRow.addView(text(state, 9, if (session.disconnectedAt == null) COLOR_GREEN else COLOR_MUTED, true))
            item.addView(titleRow)
            val durationEnd = session.disconnectedAt ?: System.currentTimeMillis()
            val duration = UsbDatabase.formatDuration(durationEnd - session.connectedAt)
            val disconnectedInfo = session.disconnectedAt?.let { " • Ended ${dateTime(it)}" } ?: " • Still connected"
            item.addView(text("${dateTime(session.connectedAt)} • $duration$disconnectedInfo", 10, COLOR_MUTED, false).withTop(4))
            val annotations = mutableListOf<String>()
            if (session.estimatedDisconnect) annotations += "unplug time estimated"
            if (session.note.isNotBlank()) annotations += session.note
            val annotationText = if (annotations.isEmpty()) "" else " • " + annotations.joinToString(" • ")
            item.addView(text("VID ${hex(session.vendorId)} / PID ${hex(session.productId)}$annotationText", 9, COLOR_MUTED, false).withTop(3))
            historyContainer.addView(item.withBottom(6))
        }
    }

    private fun exportCsv() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/csv"
            putExtra(Intent.EXTRA_TITLE, "device-activity-tracker-complete-history.csv")
        }
        try { startActivityForResult(intent, REQUEST_EXPORT) }
        catch (_: Exception) { Toast.makeText(this, "No file manager is available for exporting CSV.", Toast.LENGTH_LONG).show() }
    }

    @Deprecated("Using the platform document picker for broad compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        when (requestCode) {
            REQUEST_EXPORT -> {
                try {
                    contentResolver.openOutputStream(uri)?.use { database.writeCsv(it) }
                    Toast.makeText(this, "USB and charging history exported", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "Export failed: ${e.message ?: "unknown error"}", Toast.LENGTH_LONG).show()
                }
            }
            REQUEST_CREATE_BACKUP -> createBackupTo(uri)
            REQUEST_RESTORE_BACKUP -> {
                AlertDialog.Builder(this)
                    .setTitle("Replace current data?")
                    .setMessage("Restoring this backup replaces the USB, charging, screen-time, app history and saved settings currently on this phone. Make a backup of the current data first if you want to keep it.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Restore") { _, _ -> restoreBackupFrom(uri) }
                    .show()
            }
        }
    }

    private fun createBackupTo(uri: Uri) {
        stopService(Intent(this, MonitorService::class.java))
        stopService(Intent(this, UsageTrackingService::class.java))
        runWithForegroundDetectorDatabasePaused(
            operation = {
                usageCollector.runExclusively {
                    try {
                        database.close()
                        usageDb.close()
                        BackupManager.create(this, uri)
                        Toast.makeText(this, "Backup created successfully", Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        Toast.makeText(this, "Backup failed: ${e.message ?: "unknown error"}", Toast.LENGTH_LONG).show()
                    } finally {
                        try {
                            database = UsbDatabase(this)
                            usageDb = UsageAnalyticsDb(this)
                            usageCollector = UsageEventCollector(this, usageDb)
                            if (Prefs.isMonitoringEnabled(this)) startMonitorService()
                        } catch (_: Exception) { }
                    }
                }
            },
            finallyAfterResume = {
                try {
                    val usageReady = UsageTrackingPrefs.isEnabled(this) && usageCollector.hasUsageAccess()
                    val batteryReady = BatteryTrackingPrefs.isEnabled(this) && BatteryStatsCollector.hasRequiredPermissions(this)
                    if (usageReady || batteryReady || BatterySessionCapturePrefs.isEnabled(this)) UsageTrackingService.start(this)
                    if (currentPage == PAGE_SERVICE) refreshServicePage()
                } catch (_: Exception) { }
            }
        )
    }

    private fun restoreBackupFrom(uri: Uri) {
        uiHandler.removeCallbacks(minuteRefresh)
        uiHandler.removeCallbacks(usageSecondRefresh)
        stopService(Intent(this, MonitorService::class.java))
        stopService(Intent(this, UsageTrackingService::class.java))
        stopService(Intent(this, FloatingAppTimerService::class.java))
        runWithForegroundDetectorDatabasePaused(
            operation = {
                usageCollector.runExclusively {
                    try {
                        database.close()
                        usageDb.close()
                        BackupManager.restore(this, uri)
                        database = UsbDatabase(this)
                        usageDb = UsageAnalyticsDb(this)
                        usageCollector = UsageEventCollector(this, usageDb)
                        Prefs.setServiceAlive(this, false)
                        UsageTrackingPrefs.setServiceAlive(this, false)
                        FloatingTimerPrefs.setServiceAlive(this, false)
                        MonitorRecoveryScheduler.ensureScheduled(this)
                        if (Prefs.isMonitoringEnabled(this)) startMonitorService()
                        refreshCurrentPageData()
                        syncFloatingTimerService()
                        Toast.makeText(this, "Backup restored successfully", Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        try {
                            database = UsbDatabase(this)
                            usageDb = UsageAnalyticsDb(this)
                            usageCollector = UsageEventCollector(this, usageDb)
                        } catch (_: Exception) { }
                        Toast.makeText(this, "Restore failed: ${e.message ?: "unknown error"}", Toast.LENGTH_LONG).show()
                    }
                }
            },
            finallyAfterResume = {
                try {
                    val usageReady = UsageTrackingPrefs.isEnabled(this) && usageCollector.hasUsageAccess()
                    val batteryReady = BatteryTrackingPrefs.isEnabled(this) && BatteryStatsCollector.hasRequiredPermissions(this)
                    if (usageReady || batteryReady || BatterySessionCapturePrefs.isEnabled(this)) UsageTrackingService.start(this)
                    if (currentPage == PAGE_SERVICE) refreshServicePage()
                } catch (_: Exception) { }
            }
        )
    }

    /**
     * Orders backup/restore after the Accessibility Service has closed its own SQLite helper.
     * The matching resume broadcast is also ordered before background UsageEvents tracking restarts.
     */
    private fun runWithForegroundDetectorDatabasePaused(
        operation: () -> Unit,
        finallyAfterResume: () -> Unit
    ) {
        fun sendControlAction(action: String, after: () -> Unit) {
            val intent = Intent(action).setPackage(packageName)
            try {
                sendOrderedBroadcast(
                    intent,
                    null,
                    object : BroadcastReceiver() {
                        override fun onReceive(context: Context?, received: Intent?) = after()
                    },
                    uiHandler,
                    Activity.RESULT_OK,
                    null,
                    null
                )
            } catch (_: Exception) {
                after()
            }
        }

        sendControlAction(ForegroundWindowAccessibilityService.ACTION_PAUSE_DATABASE) {
            try {
                operation()
            } finally {
                sendControlAction(ForegroundWindowAccessibilityService.ACTION_RESUME_DATABASE) {
                    finallyAfterResume()
                }
            }
        }
    }

    private fun addStat(parent: LinearLayout, label: String): TextView {
        val wrapper = card().apply { setPadding(dp(12), dp(10), dp(10), dp(10)) }
        wrapper.addView(text("${sectionSymbol(label)}  $label", 10, COLOR_MUTED, true))
        val value = text("0", 23, COLOR_TEXT, true).withTop(4) as TextView
        wrapper.addView(value)
        parent.addView(wrapper, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(7) })
        return value
    }

    private fun sectionTitle(value: String): TextView = text("${sectionSymbol(value)}  $value", 17, COLOR_TEXT, true).apply {
        setPadding(0, dp(2), 0, dp(1))
    }

    private fun usageListActionButton(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 12f
        setTextColor(COLOR_ACCENT_DARK)
        background = rounded(COLOR_SURFACE, COLOR_BORDER, 12)
        minimumHeight = dp(38)
        setPadding(dp(18), 0, dp(18), 0)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            dp(42)
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(7)
        }
        setOnClickListener { action() }
    }

    private fun text(value: String, sp: Int, color: Int, bold: Boolean): TextView = TextView(this).apply {
        text = value
        textSize = sp.toFloat()
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        includeFontPadding = true
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.rgb(19, 31, 47), COLOR_SURFACE)).apply {
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Color.rgb(39, 57, 76))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) elevation = dp(2).toFloat()
    }

    private fun rounded(fill: Int, stroke: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != Color.TRANSPARENT) setStroke(dp(1), stroke)
    }

    private fun View.withTop(value: Int): View {
        val params = layoutParams ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (params is ViewGroup.MarginLayoutParams) params.topMargin = dp(value)
        layoutParams = params
        return this
    }

    private fun View.withBottom(value: Int): View {
        val params = layoutParams ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (params is ViewGroup.MarginLayoutParams) params.bottomMargin = dp(value)
        layoutParams = params
        return this
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun hex(value: Int): String = "0x%04X".format(Locale.US, value)
    private fun dateTime(value: Long): String = SimpleDateFormat("dd MMM, HH:mm:ss", Locale.getDefault()).format(Date(value))
    private fun relativeDuration(value: Long): String = UsbDatabase.formatDuration(System.currentTimeMillis() - value) + " ago"

    companion object {
        private const val REQUEST_NOTIFICATIONS = 601
        private const val REQUEST_EXPORT = 602
        private const val STATE_PAGE = "selected_page"
        private const val STATE_USAGE_SECTION = "selected_usage_section"
        private const val STATE_BATTERY_PERIOD = "selected_battery_period"
        private const val STATE_BATTERY_SECTION = "selected_battery_section"
        private const val STATE_BATTERY_DRILL_YEAR = "battery_drill_year"
        private const val STATE_BATTERY_DRILL_MONTH = "battery_drill_month"
        private const val STATE_BATTERY_DRILL_DATE = "battery_drill_date"
        private const val STATE_BATTERY_START = "battery_custom_start"
        private const val STATE_BATTERY_END = "battery_custom_end"
        private const val SECTION_APP_USAGE = "app_usage"
        private const val SECTION_SCREEN_HISTORY = "screen_history"
        private const val PAGE_HOME = "home"
        private const val PAGE_USB = "usb"
        private const val PAGE_USAGE = "usage"
        private const val PAGE_BATTERY = "battery"
        private const val PAGE_24H = "24h"
        private const val PAGE_SERVICE = "service"
        private const val ONE_MINUTE_MS = 60_000L
        private const val ONE_SECOND_MS = 1_000L
        private const val DURATION_LABEL_REFRESH_MS = 5_000L
        private const val LIVE_ANALYTICS_REFRESH_MS = 5_000L
        private const val HOURLY_TIMELINE_REBUILD_INTERVAL_MS = 15_000L
        private const val BATTERY_HEALTH_SUMMARY_REFRESH_MS = 30_000L
        private const val UNATTRIBUTED_BATTERY_REFRESH_INTERVAL_MS = 10_000L
        private const val INITIAL_USAGE_LIST_LIMIT = 10
        private const val USAGE_LIST_PAGE_SIZE = 50
        private const val RECENT_SESSION_PAGE_SIZE = 50
        // True AMOLED palette: the app canvas and system bars use absolute black.
        private val COLOR_BG = Color.rgb(7, 12, 20)
        private val COLOR_SURFACE = Color.rgb(17, 27, 42)
        private val COLOR_BORDER = Color.rgb(39, 57, 78)
        private val COLOR_TEXT = Color.rgb(239, 246, 255)
        private val COLOR_MUTED = Color.rgb(151, 169, 190)
        private val COLOR_ACCENT = Color.rgb(45, 212, 191)
        private val COLOR_ACCENT_DARK = Color.rgb(103, 232, 207)
        private val COLOR_GREEN = Color.rgb(74, 222, 128)
        // Used for inactive, pending, or permission-needed status pills.
        private val COLOR_AMBER = Color.rgb(251, 191, 36)
    }
}
