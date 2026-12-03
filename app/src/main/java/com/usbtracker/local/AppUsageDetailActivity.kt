package com.usbtracker.local

import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** Detailed, calendar-bucketed foreground usage for a selected application. */
class AppUsageDetailActivity : Activity() {
    private lateinit var usageDb: UsageAnalyticsDb
    private lateinit var usageCollector: UsageEventCollector
    private lateinit var content: LinearLayout
    private lateinit var pageScroll: ScrollView
    private lateinit var packageName: String
    private lateinit var period: String
    private var pageReady = false
    private var expandedYear: Int? = null
    private var expandedMonth: YearMonth? = null
    private var expandedDate: LocalDate? = null

    private val refreshHandler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (!pageReady) return
            try {
                usageCollector.collect()
                render()
            } catch (_: Exception) { }
            refreshHandler.postDelayed(this, 30_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        packageName = intent.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
        period = intent.getStringExtra(EXTRA_PERIOD) ?: "Today"
        if (packageName.isBlank()) {
            finish()
            return
        }

        window.statusBarColor = COLOR_BG
        window.navigationBarColor = COLOR_BG
        usageDb = UsageAnalyticsDb(this)
        usageCollector = UsageEventCollector(this, usageDb)

        pageScroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(COLOR_BG)
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(26))
        }
        pageScroll.addView(content)
        setContentView(pageScroll)
        pageReady = true
        try { usageCollector.collect() } catch (_: Exception) { }
        render()
    }

    override fun onResume() {
        super.onResume()
        FloatingTimerPrefs.setMainUiVisible(this, true)
        if (pageReady) {
            try { usageCollector.collect() } catch (_: Exception) { }
            render()
            refreshHandler.removeCallbacks(refreshRunnable)
            refreshHandler.postDelayed(refreshRunnable, 30_000L)
        }
    }

    override fun onPause() {
        FloatingTimerPrefs.setMainUiVisible(this, false)
        refreshHandler.removeCallbacks(refreshRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        pageReady = false
        refreshHandler.removeCallbacksAndMessages(null)
        if (::usageDb.isInitialized) usageDb.close()
        super.onDestroy()
    }

    private enum class BreakdownLevel { YEARS, MONTHS, DAYS, HOURS }
    private data class ActiveScope(val start: Long, val end: Long, val label: String)

    private fun render() {
        val previousScrollY = if (::pageScroll.isInitialized) pageScroll.scrollY else 0
        content.removeAllViews()
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val firstRecorded = usageDb.firstAppStart(packageName)
        val suppliedStart = intent.getLongExtra(EXTRA_START_MILLIS, Long.MIN_VALUE)
        val suppliedEnd = intent.getLongExtra(EXTRA_END_MILLIS, Long.MIN_VALUE)
        val hasExplicitRange = suppliedStart != Long.MIN_VALUE && suppliedEnd != Long.MIN_VALUE
        val requestedStart = if (hasExplicitRange) suppliedStart else (usageDb.periodStart(period, now) ?: firstRecorded ?: 0L)
        val requestedEnd = if (hasExplicitRange) suppliedEnd else now + 1L
        val rangeStart = if (period == "Lifetime" && firstRecorded != null) maxOf(requestedStart, firstRecorded) else requestedStart
        val rangeEnd = minOf(requestedEnd, now + 1L)
        val scope = activeScope(rangeStart, rangeEnd, zone)
        val rangeTotals = usageDb.appTotalsBetween(scope.start, scope.end, now)
        val allAppsMillis = rangeTotals.sumOf { it.millis.coerceAtLeast(0L) }
        val appMillis = rangeTotals.firstOrNull { it.packageName == packageName }?.millis ?: 0L
        val appSessionCount = rangeTotals.firstOrNull { it.packageName == packageName }?.launches ?: 0
        val batteryUsage = usageDb.appBatteryUsageBetween(packageName, scope.start, scope.end, now)
        val share = if (allAppsMillis <= 0L) 0 else
            ((appMillis.toDouble() / allAppsMillis.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)

        val back = TextView(this).apply {
            text = "‹   Back to app usage"
            textSize = 14f
            setTextColor(COLOR_ACCENT)
            setPadding(dp(2), dp(8), dp(8), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener { finish() }
        }
        content.addView(back)

        val title = TextView(this).apply {
            text = "APP USAGE DETAILS"
            textSize = 11f
            setTextColor(COLOR_ACCENT)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.08f
        }
        content.addView(title.withBottom(11))

        val appCard = card().apply { setPadding(dp(15), dp(15), dp(15), dp(15)) }
        val appRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val icon = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(loadAppIcon(packageName))
        }
        appRow.addView(icon, LinearLayout.LayoutParams(dp(52), dp(52)))
        val nameColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        val nameHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        nameHeader.addView(label(loadAppName(packageName), 17, COLOR_TEXT, true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        nameHeader.addView(InfoPopup.icon(this, "Package: $packageName\n\nThis page shows foreground usage for the selected app. Background process activity is not included."),
            LinearLayout.LayoutParams(dp(30), dp(30)))
        nameColumn.addView(nameHeader)
        nameColumn.addView(label(scope.label, 10, COLOR_MUTED, false).withTop(4))
        appRow.addView(nameColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        appCard.addView(appRow)
        appCard.addView(label(formatDuration(appMillis), 28, COLOR_TEXT, true).withTop(3))
        appCard.addView(label("$appSessionCount launches", 11, COLOR_MUTED, true).withTop(3))
        appCard.addView(label("$share% of all apps’ combined foreground time", 12, COLOR_ACCENT, true).withTop(5))
        appCard.addView(infoHeader("Estimated battery consumption",
            "Battery values are estimates from device current readings and foreground-session overlap. They are not direct app-specific hardware measurements. On-battery time counts only this app's foreground overlap during valid discharge-estimation intervals. Average mA uses on-battery attribution time; average W uses only intervals with valid energy readings, not total app usage. Joules are estimated from whole-device current and voltage and allocated by the same foreground overlap. Charging-period app usage remains included in total usage and Screen Time. Earlier records do not contain reconstructable on-battery time.", 11, COLOR_MUTED, true).withTop(16))
        if (batteryUsage.consumedMah > 0.0) {
            appCard.addView(label("~${formatBatteryMah(batteryUsage.consumedMah)} mAh", 24, COLOR_TEXT, true).withTop(3))
            val attributionText = if (batteryUsage.batteryAttributionMillis > 0L) {
                "On battery: ${formatDuration(batteryUsage.batteryAttributionMillis)}"
            } else {
                "On-battery time unavailable for older records"
            }
            appCard.addView(label(attributionText, 11, COLOR_TEXT, true).withTop(4))
            val averageMa = formatBatteryAverageMa(batteryUsage.consumedMah, batteryUsage.batteryAttributionMillis)
            val averageText = averageMa?.let { "${it} mA average current" } ?: "Average current unavailable"
            appCard.addView(label(averageText, 11, COLOR_ACCENT, true).withTop(4))
            if (batteryUsage.energySampleCount > 0 && batteryUsage.consumedJoules > 0.0) {
                val complete = batteryUsage.energySampleCount >= batteryUsage.sampleCount
                val averagePower = if (complete) formatBatteryAveragePower(
                    batteryUsage.consumedJoules, batteryUsage.energyAttributionMillis
                ) else null
                val energyText = "${formatBatteryEnergy(batteryUsage.consumedJoules)} total energy · ${averagePower ?: "average power unavailable"}" +
                    if (complete) "" else " · partial energy coverage"
                appCard.addView(label(energyText, 12, COLOR_ACCENT, true).withTop(7))
            } else {
                appCard.addView(label("Energy history unavailable for this period", 11, COLOR_MUTED, false).withTop(7))
            }
        } else {
            appCard.addView(label(
                if (BatteryTrackingPrefs.isEnabled(this)) "Collecting battery samples…" else "Battery estimates are off",
                11, COLOR_MUTED, false
            ).withTop(4))
        }
        content.addView(appCard.withBottom(18))

        val firstDate = Instant.ofEpochMilli(scope.start).atZone(zone).toLocalDate()
        val lastDate = Instant.ofEpochMilli((scope.end - 1L).coerceAtLeast(scope.start)).atZone(zone).toLocalDate()
        val rootLevel = rootBreakdownLevel(firstDate, lastDate)
        val subtitle = when {
            expandedDate != null || (expandedDate == null && rootLevel == BreakdownLevel.HOURS) -> "Hourly usage · launches and battery estimates when available"
            expandedMonth != null -> "Daily usage for the selected month"
            expandedYear != null -> "Monthly usage for the selected year"
            rootLevel == BreakdownLevel.YEARS -> "Years → months → days → hours"
            rootLevel == BreakdownLevel.MONTHS -> "Months → days → hours"
            else -> "Days → hours"
        }
        content.addView(infoHeader("Usage breakdown",
            "$subtitle. Durations are calculated from locally stored foreground sessions; background process time is not included. This page refreshes automatically while open.", 17, COLOR_TEXT, true).withBottom(4))
        renderBreakdown(scope.start, scope.end, now, zone, firstDate, lastDate, rootLevel)
        pageScroll.post { pageScroll.scrollTo(0, previousScrollY) }
    }

    private fun infoHeader(
        title: String,
        message: String,
        size: Int = 16,
        color: Int = COLOR_TEXT,
        bold: Boolean = true
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val symbol = when {
            title.contains("battery", ignoreCase = true) -> "▣"
            title.contains("usage", ignoreCase = true) -> "▦"
            title.contains("history", ignoreCase = true) -> "◷"
            else -> "◇"
        }
        addView(label("$symbol  $title", size, color, bold),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(InfoPopup.icon(this@AppUsageDetailActivity, message),
            LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginStart = dp(8) })
    }

    private fun activeScope(start: Long, end: Long, zone: ZoneId): ActiveScope {
        val firstDate = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
        val lastDate = Instant.ofEpochMilli((end - 1L).coerceAtLeast(start)).atZone(zone).toLocalDate()
        val selectedRange = when {
            expandedDate != null -> {
                val date = expandedDate!!
                val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
                val dayEnd = date.plusDays(1L).atStartOfDay(zone).toInstant().toEpochMilli()
                maxOf(start, dayStart) to minOf(end, dayEnd)
            }
            expandedMonth != null -> {
                val month = expandedMonth!!
                val monthStart = month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val monthEnd = month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
                maxOf(start, monthStart) to minOf(end, monthEnd)
            }
            expandedYear != null -> {
                val yearStart = LocalDate.of(expandedYear!!, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
                val yearEnd = LocalDate.of(expandedYear!! + 1, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
                maxOf(start, yearStart) to minOf(end, yearEnd)
            }
            else -> start to end
        }
        val scopeStart = selectedRange.first.coerceAtLeast(start)
        val scopeEnd = selectedRange.second.coerceAtMost(end).coerceAtLeast(scopeStart)
        val label = when {
            expandedDate != null -> expandedDate!!.format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.getDefault()))
            expandedMonth != null -> expandedMonth!!.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault()))
            expandedYear != null -> expandedYear!!.toString()
            else -> when (period) {
                "Today" -> "Today"
                "This week" -> "This week"
                "This month" -> "This month"
                "This year" -> "This year"
                "Lifetime" -> "Lifetime · ${firstDate.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault()))} – ${lastDate.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault()))}"
                else -> "Date range · ${firstDate.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault()))} – ${lastDate.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault()))}"
            }
        }
        return ActiveScope(scopeStart, scopeEnd, label)
    }

    private fun rootBreakdownLevel(firstDate: LocalDate, lastDate: LocalDate): BreakdownLevel {
        val days = ChronoUnit.DAYS.between(firstDate, lastDate) + 1L
        val months = ChronoUnit.MONTHS.between(YearMonth.from(firstDate), YearMonth.from(lastDate)) + 1L
        return when {
            period == "Today" -> BreakdownLevel.HOURS
            period == "This year" -> BreakdownLevel.MONTHS
            days <= 1L -> BreakdownLevel.HOURS
            firstDate.year != lastDate.year || days > 366L -> BreakdownLevel.YEARS
            months > 1L -> BreakdownLevel.MONTHS
            else -> BreakdownLevel.DAYS
        }
    }

    private fun renderBreakdown(
        start: Long,
        end: Long,
        now: Long,
        zone: ZoneId,
        firstDate: LocalDate,
        lastDate: LocalDate,
        rootLevel: BreakdownLevel
    ) {
        fun clippedRange(bucketStartDate: LocalDate, bucketEndDateExclusive: LocalDate): Pair<Long, Long> {
            val bucketStart = bucketStartDate.atStartOfDay(zone).toInstant().toEpochMilli()
            val bucketEnd = bucketEndDateExclusive.atStartOfDay(zone).toInstant().toEpochMilli()
            val visibleStart = maxOf(start, bucketStart)
            val visibleEnd = minOf(end, bucketEnd)
            return visibleStart to maxOf(visibleStart, visibleEnd)
        }

        fun addBack(text: String, action: () -> Unit) {
            content.addView(label("‹  $text", 11, COLOR_ACCENT, true).apply {
                setPadding(0, dp(3), dp(8), dp(10))
                isClickable = true
                isFocusable = true
                setOnClickListener { action() }
            })
        }

        // App-usage values are displayed from every stored record. Monitoring coverage is
        // diagnostic metadata only and must never qualify, hide, or gate an app total.
        fun displayTotal(total: Long): String =
            if (total > 0L) formatDuration(total) else "No usage recorded"

        fun addBucketRow(
            title: String, total: Long, max: Long,
            energy: UsageAnalyticsDb.AppBatteryUsage? = null,
            onClick: (() -> Unit)? = null
        ) {
            val rowCard = card().apply {
                setPadding(dp(12), dp(10), dp(12), dp(10))
                if (onClick != null) {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onClick() }
                }
            }
            val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.addView(label(title, 12, COLOR_TEXT, true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            top.addView(label(displayTotal(total), 12,
                if (total > 0L) COLOR_ACCENT else COLOR_MUTED, true))
            rowCard.addView(top)
            val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                this.max = 100
                this.progress = if (max <= 0L) 0 else ((total.toDouble() / max.toDouble()) * 100.0).toInt().coerceIn(0, 100)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
                    progressTintList = android.content.res.ColorStateList.valueOf(COLOR_ACCENT)
                    progressBackgroundTintList = android.content.res.ColorStateList.valueOf(COLOR_BORDER)
                }
            }
            rowCard.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply { topMargin = dp(8) })
            if (energy != null && energy.energySampleCount > 0 && energy.consumedJoules > 0.0) {
                val complete = energy.energySampleCount >= energy.sampleCount
                val power = if (complete) formatBatteryAveragePower(energy.consumedJoules, energy.energyAttributionMillis) else null
                rowCard.addView(label(
                    "${formatBatteryEnergy(energy.consumedJoules)} energy · ${power ?: "average power unavailable"}" +
                        if (complete) "" else " · partial energy",
                    10, COLOR_ACCENT, true
                ).withTop(5))
            }
            content.addView(rowCard.withBottom(6))
        }

        val selectedDate = expandedDate ?: if (rootLevel == BreakdownLevel.HOURS) firstDate else null
        when {
            selectedDate != null -> {
                if (expandedDate != null) addBack("Back to days") { expandedDate = null; render() }
                content.addView(label(selectedDate.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.getDefault())),
                    12, COLOR_TEXT, true).withBottom(6))
                val hours = usageDb.hourlyActivityForDate(selectedDate, now)
                val dayStart = selectedDate.atStartOfDay(zone).toInstant().toEpochMilli()
                val dayEnd = selectedDate.plusDays(1L).atStartOfDay(zone).toInstant().toEpochMilli()
                val dailyTotal = usageDb.appUsageBetween(packageName, maxOf(start, dayStart), minOf(end, dayEnd), now)
                val hourlyTotal = hours.sumOf { hour -> hour.apps.firstOrNull { it.packageName == packageName }?.usageMillis ?: 0L }
                // A current-day scope ends at 'now', not midnight. Match the daily-archive
                // inclusion rule by checking that the selected day has entered the scope.
                val legacyRecord = if (dayStart >= start && dayStart < end) {
                    usageDb.legacyAppUsageForDate(selectedDate).firstOrNull { it.packageName == packageName }
                } else null
                val recoveredMillis = hours.sumOf { hour ->
                    hour.apps.firstOrNull { it.packageName == packageName && it.reconstructedFromUsageEvents }
                        ?.usageMillis?.coerceAtLeast(0L) ?: 0L
                }
                val hasDailyOnlyTime = dailyTotal > hourlyTotal + 999L
                if (legacyRecord != null) {
                    content.addView(card().apply {
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        addView(label("Daily app record", 11, COLOR_ACCENT, true))
                        val recoveryNote = if (recoveredMillis > 0L) {
                            "${formatDuration(recoveredMillis)} of hourly detail recovered from Android's timestamped usage events. Any remaining difference is retained as daily-only time."
                        } else {
                            "This daily total is included above. Android did not provide enough timestamped events to place this time into individual hours."
                        }
                        addView(label(
                            "${formatDuration(legacyRecord.millis)} · ${legacyRecord.launches} launches. $recoveryNote",
                            10, COLOR_MUTED, false
                        ).withTop(4))
                    }.withBottom(7))
                } else if (hasDailyOnlyTime) {
                    val unplacedMillis = (dailyTotal - hourlyTotal).coerceAtLeast(0L)
                    content.addView(label(
                        "${formatDuration(unplacedMillis)} of recorded foreground time still has no recoverable hourly timestamp",
                        10, COLOR_MUTED, false
                    ).withBottom(7))
                }
                if (hours.isEmpty()) {
                    content.addView(card().apply {
                        setPadding(dp(14), dp(14), dp(14), dp(14))
                        addView(label("No hourly records are available for this date.", 12, COLOR_MUTED, false))
                    })
                } else {
                    hours.forEach { hour ->
                        val appLine = hour.apps.firstOrNull { it.packageName == packageName }
                        val duration = appLine?.usageMillis ?: 0L
                        val mainValue = when {
                            hour.status == "FUTURE" -> "Not yet elapsed"
                            duration > 0L -> displayTotal(duration)
                            legacyRecord != null || hasDailyOnlyTime -> "Hourly detail unavailable"
                            else -> displayTotal(0L)
                        }
                        val launches = when {
                            (appLine?.launches ?: 0) > 0 -> "${appLine?.launches} launches"
                            hour.status == "FUTURE" -> "Not started"
                            legacyRecord != null -> "Daily launches not split by hour"
                            hasDailyOnlyTime -> "Hourly launch count unavailable"
                            else -> "0 launches recorded"
                        }
                        val battery = if (appLine != null && appLine.consumedMah > 0.0)
                            "~${formatBatteryMah(appLine.consumedMah)} mAh"
                        else "Battery estimate unavailable"
                        val energy = if (appLine != null && appLine.energySampleCount > 0 && appLine.consumedJoules > 0.0) {
                            val complete = appLine.energySampleCount >= appLine.batterySampleCount
                            val power = if (complete) formatBatteryAveragePower(appLine.consumedJoules, appLine.energyAttributionMillis) else null
                            "${formatBatteryEnergy(appLine.consumedJoules)} · ${power ?: "average power unavailable"}" +
                                if (complete) "" else " · partial energy"
                        } else "Energy unavailable"
                        val attribution = when {
                            (appLine?.batteryAttributionMillis ?: 0L) > 0L ->
                                "On battery: ${formatDuration(appLine!!.batteryAttributionMillis)}"
                            appLine != null && appLine.consumedMah > 0.0 -> "On-battery time unavailable for older data"
                            else -> "On-battery time unavailable"
                        }
                        val local = Instant.ofEpochMilli(hour.hourStart).atZone(zone)
                        val hourCard = card().apply { setPadding(dp(12), dp(9), dp(12), dp(9)) }
                        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                        top.addView(label("${hourLabel(local.hour)} – ${hourLabel(local.hour + 1)}", 12, COLOR_TEXT, true),
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        top.addView(label(mainValue, 12, if (duration > 0L) COLOR_ACCENT else COLOR_MUTED, true))
                        hourCard.addView(top)
                        hourCard.addView(label("$launches · $battery", 10, COLOR_MUTED, false).withTop(4))
                        if (appLine?.reconstructedFromUsageEvents == true) {
                            hourCard.addView(label("Usage timing recovered from Android event history", 9, COLOR_ACCENT, false).withTop(3))
                        }
                        hourCard.addView(label(energy, 10, COLOR_ACCENT, true).withTop(3))
                        hourCard.addView(label(attribution, 10, COLOR_MUTED, false).withTop(3))
                        content.addView(hourCard.withBottom(6))
                    }
                }
            }

            expandedMonth != null -> {
                val month = expandedMonth!!
                addBack(if (expandedYear != null) "Back to months" else "Back to period overview") {
                    expandedMonth = null
                    render()
                }
                content.addView(label(month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())),
                    12, COLOR_TEXT, true).withBottom(7))
                val monthStart = maxOf(month.atDay(1), firstDate)
                val monthEnd = minOf(month.atEndOfMonth(), lastDate)
                if (monthEnd.isBefore(monthStart)) {
                    content.addView(label("No dates in this month are within the selected period.", 11, COLOR_MUTED, false))
                } else {
                    val totals = usageDb.dailyAppUsageTotalsForPackage(packageName, monthStart, monthEnd, now)
                    val maximum = (totals.maxOfOrNull { it.totalMillis } ?: 0L).coerceAtLeast(1L)
                    totals.forEach { item ->
                        val day = item.date
                        val total = item.totalMillis
                        val energy = usageDb.appBatteryUsageBetween(packageName,
                            day.atStartOfDay(zone).toInstant().toEpochMilli(), day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), now)
                        addBucketRow(day.format(DateTimeFormatter.ofPattern("EEE, dd MMM yyyy", Locale.getDefault())),
                            total, maximum, energy) {
                            expandedDate = day
                            render()
                        }
                    }
                }
            }

            expandedYear != null -> {
                val year = expandedYear!!
                addBack("Back to years") { expandedYear = null; render() }
                content.addView(label(year.toString(), 12, COLOR_TEXT, true).withBottom(7))
                val monthRows = mutableListOf<Pair<YearMonth, Long>>()
                for (monthNumber in 12 downTo 1) {
                    val month = YearMonth.of(year, monthNumber)
                    val range = clippedRange(month.atDay(1), month.plusMonths(1).atDay(1))
                    if (range.second <= range.first) continue
                    val total = usageDb.appUsageBetween(packageName, range.first, range.second, now)
                    monthRows += month to total
                }
                val maximum = (monthRows.maxOfOrNull { it.second } ?: 0L).coerceAtLeast(1L)
                monthRows.forEach { (month, total) ->
                    val monthRange = clippedRange(month.atDay(1), month.plusMonths(1).atDay(1))
                    val energy = usageDb.appBatteryUsageBetween(packageName, monthRange.first, monthRange.second, now)
                    addBucketRow(month.format(DateTimeFormatter.ofPattern("MMMM", Locale.getDefault())),
                        total, maximum, energy) {
                        expandedMonth = month
                        render()
                    }
                }
            }

            else -> when (rootLevel) {
                BreakdownLevel.YEARS -> {
                    val yearRows = mutableListOf<Pair<Int, Long>>()
                    for (year in lastDate.year downTo firstDate.year) {
                        val range = clippedRange(LocalDate.of(year, 1, 1), LocalDate.of(year + 1, 1, 1))
                        if (range.second > range.first) {
                            val total = usageDb.appUsageBetween(packageName, range.first, range.second, now)
                            yearRows += year to total
                        }
                    }
                    val maximum = (yearRows.maxOfOrNull { it.second } ?: 0L).coerceAtLeast(1L)
                    yearRows.forEach { (year, total) ->
                        val yearRange = clippedRange(LocalDate.of(year, 1, 1), LocalDate.of(year + 1, 1, 1))
                        val energy = usageDb.appBatteryUsageBetween(packageName, yearRange.first, yearRange.second, now)
                        addBucketRow(year.toString(), total, maximum, energy) {
                            expandedYear = year
                            render()
                        }
                    }
                }

                BreakdownLevel.MONTHS -> {
                    val monthRows = mutableListOf<Pair<YearMonth, Long>>()
                    var month = YearMonth.from(lastDate)
                    val firstMonth = YearMonth.from(firstDate)
                    while (!month.isBefore(firstMonth)) {
                        val rowMonth = month
                        val range = clippedRange(rowMonth.atDay(1), rowMonth.plusMonths(1).atDay(1))
                        if (range.second > range.first) {
                            val total = usageDb.appUsageBetween(packageName, range.first, range.second, now)
                            monthRows += rowMonth to total
                        }
                        month = month.minusMonths(1L)
                    }
                    val maximum = (monthRows.maxOfOrNull { it.second } ?: 0L).coerceAtLeast(1L)
                    monthRows.forEach { (rowMonth, total) ->
                        val rowRange = clippedRange(rowMonth.atDay(1), rowMonth.plusMonths(1).atDay(1))
                        val energy = usageDb.appBatteryUsageBetween(packageName, rowRange.first, rowRange.second, now)
                        addBucketRow(rowMonth.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())),
                            total, maximum, energy) {
                            expandedMonth = rowMonth
                            render()
                        }
                    }
                }

                BreakdownLevel.DAYS -> {
                    val totals = usageDb.dailyAppUsageTotalsForPackage(packageName, firstDate, lastDate, now)
                    val maximum = (totals.maxOfOrNull { it.totalMillis } ?: 0L).coerceAtLeast(1L)
                    totals.forEach { item ->
                        val day = item.date
                        val total = item.totalMillis
                        val energy = usageDb.appBatteryUsageBetween(packageName,
                            day.atStartOfDay(zone).toInstant().toEpochMilli(), day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), now)
                        addBucketRow(day.format(DateTimeFormatter.ofPattern("EEEE, dd MMM yyyy", Locale.getDefault())),
                            total, maximum, energy) {
                            expandedDate = day
                            render()
                        }
                    }
                }

                BreakdownLevel.HOURS -> Unit
            }
        }
    }

    private fun hourLabel(hour: Int): String {
        val normalized = hour % 24
        val display = when (val h = normalized % 12) { 0 -> 12; else -> h }
        return "$display ${if (normalized < 12) "AM" else "PM"}"
    }

    private fun formatDuration(millis: Long): String {
        val totalSeconds = millis.coerceAtLeast(0L) / 1_000L
        val days = totalSeconds / 86_400L
        val hours = (totalSeconds % 86_400L) / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return when {
            days > 0L -> "${days}d ${hours}h ${minutes}m ${seconds}s"
            hours > 0L -> "${hours}h ${minutes}m ${seconds}s"
            minutes > 0L -> "${minutes}m ${seconds}s"
            else -> "${seconds}s"
        }
    }

    private fun loadAppName(pkg: String): String = try {
        val info = packageManager.getApplicationInfo(pkg, 0)
        packageManager.getApplicationLabel(info).toString()
    } catch (_: PackageManager.NameNotFoundException) { pkg }

    private fun loadAppIcon(pkg: String) = try {
        packageManager.getApplicationIcon(pkg)
    } catch (_: Exception) {
        packageManager.defaultActivityIcon
    }

    private fun label(value: String, size: Int, color: Int, bold: Boolean): TextView = TextView(this).apply {
        text = value
        textSize = size.toFloat()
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
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) elevation = dp(2).toFloat()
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

    companion object {
        const val EXTRA_PACKAGE_NAME = "com.usbtracker.local.extra.APP_PACKAGE_NAME"
        const val EXTRA_PERIOD = "com.usbtracker.local.extra.APP_USAGE_PERIOD"
        const val EXTRA_START_MILLIS = "com.usbtracker.local.extra.APP_USAGE_START_MILLIS"
        const val EXTRA_END_MILLIS = "com.usbtracker.local.extra.APP_USAGE_END_MILLIS"
        private val COLOR_BG = Color.rgb(7, 12, 20)
        private val COLOR_SURFACE = Color.rgb(17, 27, 42)
        private val COLOR_BORDER = Color.rgb(39, 57, 78)
        private val COLOR_TEXT = Color.rgb(239, 246, 255)
        private val COLOR_MUTED = Color.rgb(151, 169, 190)
        private val COLOR_ACCENT = Color.rgb(45, 212, 191)
    }
}
