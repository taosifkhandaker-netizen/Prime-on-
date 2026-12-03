package com.usbtracker.local

import android.app.Activity
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Canvas
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

private const val SESSION_BG = 0xFF070C14.toInt()
private const val SESSION_CARD = 0xFF131F2F.toInt()
private const val SESSION_LINE = 0xFF293B50.toInt()
private const val SESSION_TEXT = 0xFFEAF2FB.toInt()
private const val SESSION_MUTED = 0xFF9BAFC4.toInt()
private const val SESSION_ACCENT = 0xFF2DD4BF.toInt()

class BatterySessionHistoryActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var emptyText: TextView
    private lateinit var moreButton: Button
    private lateinit var typeSpinner: Spinner
    private lateinit var fromButton: Button
    private lateinit var toButton: Button
    private var fromDateTime: LocalDateTime? = null
    private var toDateTime: LocalDateTime? = null
    private var offset = 0
    private var exhausted = false
    private val pageSize = 100
    private val dateFormat = SimpleDateFormat("EEE, dd MMM yyyy · HH:mm", Locale.getDefault())

    override fun onResume() {
        super.onResume()
        FloatingTimerPrefs.setMainUiVisible(this, true)
    }

    override fun onPause() {
        FloatingTimerPrefs.setMainUiVisible(this, false)
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(SESSION_BG) }
        val scroll = ScrollView(this).apply { setFillViewport(true) }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(18), dp(16), dp(24)) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f)); scroll.addView(body)

        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        header.addView(Button(this).apply {
            text = "‹ Back"; isAllCaps = false; setOnClickListener { finish() }
        })
        header.addView(TextView(this).apply {
            text = "Session history"; textSize = 21f; setTextColor(SESSION_TEXT); typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(header)
        body.addView(TextView(this).apply {
            text = "All recorded charging and discharging sessions · newest first"; textSize = 12f; setTextColor(SESSION_MUTED)
        }.withTop(dp(5)))

        val filters = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(SESSION_CARD, SESSION_LINE); setPadding(dp(12), dp(12), dp(12), dp(12)) }
        filters.addView(TextView(this).apply { text = "Session type"; textSize = 12f; setTextColor(SESSION_MUTED) })
        typeSpinner = Spinner(this)
        typeSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("All sessions", "Charging", "Discharging"))
        filters.addView(typeSpinner.withTop(dp(3)))
        val dates = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fromButton = Button(this).apply { text = "From date: Any"; isAllCaps = false; setOnClickListener { pickDate(true) } }
        toButton = Button(this).apply { text = "To date: Any"; isAllCaps = false; setOnClickListener { pickDate(false) } }
        dates.addView(fromButton, LinearLayout.LayoutParams(0, -2, 1f))
        dates.addView(toButton, LinearLayout.LayoutParams(0, -2, 1f))
        filters.addView(dates.withTop(dp(5)))
        filters.addView(Button(this).apply {
            text = "Reset filters"; isAllCaps = false; setOnClickListener {
                fromDateTime = null; toDateTime = null; typeSpinner.setSelection(0); updateFilterLabels(); reload()
            }
        }.withTop(dp(4)))
        body.addView(filters.withTop(dp(14)))
        typeSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) { reload() }
        }

        emptyText = TextView(this).apply { text = "Loading sessions…"; textSize = 13f; setTextColor(SESSION_MUTED); gravity = Gravity.CENTER; setPadding(0, dp(28), 0, dp(28)) }
        body.addView(emptyText.withTop(dp(12)))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(list)
        moreButton = Button(this).apply { text = "Show More · Next 100"; isAllCaps = false; setOnClickListener { loadNextPage() } }
        body.addView(moreButton.withTop(dp(12)))

        // Attach the completed hierarchy to the Activity. Without this call Android
        // launches a blank window when the user taps See More in Battery Health.
        setContentView(root)
        reload()
    }

    private fun reload() {
        if (!::list.isInitialized) return
        offset = 0; exhausted = false
        list.removeAllViews()
        loadNextPage()
    }

    private fun loadNextPage() {
        if (exhausted) return
        val kind = when (typeSpinner.selectedItemPosition) { 1 -> "CHARGE"; 2 -> "DISCHARGE"; else -> "ALL" }
        val zone = ZoneId.systemDefault()
        val from = fromDateTime?.atZone(zone)?.toInstant()?.toEpochMilli()
        val to = toDateTime?.plusMinutes(1)?.atZone(zone)?.toInstant()?.toEpochMilli()
        val rows = try { BatteryHealth.querySessions(this, kind, from, to, pageSize + 1, offset) } catch (e: Exception) {
            emptyText.visibility = View.VISIBLE
            emptyText.text = "Could not load session history: ${e.message ?: "database error"}"
            moreButton.visibility = View.GONE
            return
        }
        if (offset == 0 && rows.isEmpty()) {
            emptyText.visibility = View.VISIBLE
            emptyText.text = "No sessions match the selected filters."
            moreButton.visibility = View.GONE
            exhausted = true
            return
        }
        emptyText.visibility = View.GONE
        val page = rows.take(pageSize)
        page.forEach { list.addView(sessionCard(it).withTop(dp(9))) }
        offset += page.size
        exhausted = rows.size <= pageSize
        moreButton.visibility = if (exhausted) View.GONE else View.VISIBLE
    }

    private fun sessionCard(record: BatteryHealth.SessionRecord): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = rounded(SESSION_CARD, SESSION_LINE)
            setPadding(dp(13), dp(12), dp(13), dp(12)); isClickable = true; isFocusable = true
            setOnClickListener { startActivity(Intent(this@BatterySessionHistoryActivity, BatterySessionDetailActivity::class.java).putExtra("session_id", record.id)) }
        }
        val charging = record.kind == "CHARGE"
        val directionSign = if (charging) "+" else "−"
        val signedPercent = if (record.deltaPercent == 0) "0" else "$directionSign${record.deltaPercent}"
        card.addView(TextView(this).apply {
            text = (if (charging) "⚡ Charging" else "↓ Discharging") + " · " + dateFormat.format(Date(record.endedAt))
            textSize = 14f; setTextColor(SESSION_TEXT); typeface = Typeface.DEFAULT_BOLD
        })
        card.addView(TextView(this).apply {
            text = "${record.startLevel}% → ${record.endLevel}%  ·  $signedPercent percentage points  ·  $directionSign${formatBatteryMah(record.totalMah)} mAh"
            textSize = 12f; setTextColor(SESSION_TEXT)
        }.withTop(dp(6)))
        val avg = record.avgPowerW?.let { String.format(Locale.getDefault(), "%.2f W", it) } ?: "—"
        val peak = record.maxOneSecondPowerW?.let { String.format(Locale.getDefault(), "%.2f W", it) } ?: "—"
        card.addView(TextView(this).apply {
            text = "${BatteryHealth.formatSessionDuration(record.durationMs)}  ·  Avg power $avg  ·  Peak 1-sec avg $peak"
            textSize = 11f; setTextColor(SESSION_MUTED)
        }.withTop(dp(4)))
        card.addView(TextView(this).apply {
            text = "${record.status} · ${record.reason}  ·  ${record.sampleCount} samples${if (record.gapCount > 0) " · ${record.gapCount} gaps" else ""}"
            textSize = 10f; setTextColor(if (record.verified) SESSION_ACCENT else SESSION_MUTED)
        }.withTop(dp(4)))
        return card
    }

    private fun pickDate(isFrom: Boolean) {
        val selected = if (isFrom) fromDateTime else toDateTime
        val d = selected?.toLocalDate() ?: LocalDate.now()
        DatePickerDialog(this, { _, year, month, day ->
            val chosenDate = LocalDate.of(year, month + 1, day)
            val defaultTime = selected?.toLocalTime() ?: if (isFrom) LocalTime.MIDNIGHT else LocalTime.of(23, 59)
            TimePickerDialog(this, { _, hour, minute ->
                val chosen = LocalDateTime.of(chosenDate, LocalTime.of(hour, minute))
                if (isFrom) fromDateTime = chosen else toDateTime = chosen
                updateFilterLabels(); reload()
            }, defaultTime.hour, defaultTime.minute, true).show()
        }, d.year, d.monthValue - 1, d.dayOfMonth).show()
    }

    private fun updateFilterLabels() {
        val format = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        fromButton.text = "From: ${fromDateTime?.format(format) ?: "Any"}"
        toButton.text = "To: ${toDateTime?.format(format) ?: "Any"}"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, stroke: Int) = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.RECTANGLE; cornerRadius = dp(18).toFloat(); setColor(color); setStroke(dp(1), stroke)
    }
    private fun View.withTop(margin: Int): View = apply { layoutParams = (layoutParams as? ViewGroup.MarginLayoutParams ?: ViewGroup.MarginLayoutParams(-1, -2)).apply { topMargin = margin } }
}

class BatterySessionDetailActivity : Activity() {
    private val dateFormat = SimpleDateFormat("EEE, dd MMM yyyy · HH:mm:ss", Locale.getDefault())
    private var activeSessionId: Long = -1L
    private var samplePageIndex: Int = 0
    private var totalStoredSampleRows: Int = 0
    private lateinit var sampleRowsContainer: LinearLayout
    private lateinit var samplePageLabel: TextView
    private lateinit var olderSamplesButton: Button
    private lateinit var newerSamplesButton: Button

    override fun onResume() {
        super.onResume()
        FloatingTimerPrefs.setMainUiVisible(this, true)
    }

    override fun onPause() {
        FloatingTimerPrefs.setMainUiVisible(this, false)
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getLongExtra("session_id", -1L)
        activeSessionId = id
        val session = BatteryHealth.session(this, id)
        val samples = if (session != null) BatteryHealth.samples(this, id, 20000) else emptyList()
        val scroll = ScrollView(this).apply { setBackgroundColor(SESSION_BG); setFillViewport(true) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(18), dp(16), dp(24)) }
        scroll.addView(root); setContentView(scroll)
        root.addView(Button(this).apply { text = "‹ Back to history"; isAllCaps = false; setOnClickListener { finish() } })
        if (session == null) {
            root.addView(TextView(this).apply { text = "Session details are unavailable."; setTextColor(SESSION_TEXT) }.withTop(dp(18)))
            return
        }
        root.addView(TextView(this).apply {
            text = if (session.kind == "CHARGE") "Charging session" else "Discharging session"
            textSize = 21f; typeface = Typeface.DEFAULT_BOLD; setTextColor(SESSION_TEXT)
        }.withTop(dp(16)))
        root.addView(TextView(this).apply { text = "${dateFormat.format(Date(session.startedAt))}\nTo ${dateFormat.format(Date(session.endedAt))}"; textSize = 12f; setTextColor(SESSION_MUTED) }.withTop(dp(5)))

        val charging = session.kind == "CHARGE"
        val directionSign = if (charging) "+" else "−"
        val signedPercent = if (session.deltaPercent == 0) "0" else "$directionSign${session.deltaPercent}"
        val stats = listOf(
            "Battery" to "${session.startLevel}% → ${session.endLevel}% ($signedPercent percentage points)",
            "Starting remaining charge" to (session.startRemainingMah?.let { "${formatBatteryMah(it)} mAh" } ?: "Unavailable from Android"),
            "Ending remaining charge" to (session.endRemainingMah?.let { "${formatBatteryMah(it)} mAh" } ?: "Unavailable from Android"),
            "${if (charging) "Charged" else "Discharged"}" to "$directionSign${formatBatteryMah(session.totalMah)} mAh",
            "Duration" to BatteryHealth.formatSessionDuration(session.durationMs),
            "On-screen duration" to BatteryHealth.formatSessionDuration(session.screenOnMillis),
            "Off-screen duration" to BatteryHealth.formatSessionDuration(session.screenOffMillis),
            "On-screen discharge" to if (charging) "Not applicable" else "${formatBatteryMah(session.screenOnDischargeMah)} mAh",
            "Off-screen discharge" to if (charging) "Not applicable" else "${formatBatteryMah(session.screenOffDischargeMah)} mAh",
            "Discharge full capacity" to if (!charging && session.estimatedCapacityMah != null) "${formatBatteryMah(session.estimatedCapacityMah)} mAh" else if (charging) "Charging estimator unchanged" else "Unavailable",
            "Remaining-health multi-point fit" to if (session.capacityPointCount > 0) {
                "${session.capacityPointCount} levels · ${session.capacitySocSpan} pp coverage · ${session.capacityFitMadMah?.let { "${formatBatteryMah(it)} mAh median residual" } ?: "no fit residual"} · separate from Charging Health"
            } else "No direct counter-based fit data",
            "Rate" to (session.rateMahPerHour?.let { "$directionSign${String.format(Locale.getDefault(), "%.1f", it)} mAh/h" } ?: "Unavailable"),
            "Average current" to (session.avgCurrentMa?.let { "$directionSign${String.format(Locale.getDefault(), "%.0f", it)} mA" } ?: "Unavailable"),
            "Average battery-side power" to (session.avgPowerW?.let { String.format(Locale.getDefault(), "%.2f W", it) } ?: "Unavailable"),
            "Maximum 1-second average power" to (session.maxOneSecondPowerW?.let { String.format(Locale.getDefault(), "%.2f W", it) } ?: "Unavailable"),
            "On-screen charging power min / avg / max" to if (charging) powerRangeText(session.screenOnPowerMinW, session.screenOnPowerAvgW, session.screenOnPowerMaxW) else "Not applicable",
            "Off-screen charging power min / avg / max" to if (charging) powerRangeText(session.screenOffPowerMinW, session.screenOffPowerAvgW, session.screenOffPowerMaxW) else "Not applicable",
            "Energy" to String.format(Locale.getDefault(), "%.3f Wh", session.energyWh),
            "Charge-counter cross-check" to (session.counterDeltaMah?.let { "$directionSign${String.format(Locale.getDefault(), "%.1f", it)} mAh" } ?: "Unavailable"),
            "mAh source" to session.integrationSource,
            "Average voltage" to (session.avgVoltageMv?.let { String.format(Locale.getDefault(), "%.3f V", it / 1000.0) } ?: "Unavailable"),
            "Average temperature" to (session.avgTempTenths?.let { String.format(Locale.getDefault(), "%.1f °C", it / 10.0) } ?: "Unavailable"),
            "Maximum temperature" to (session.maxTempTenths?.let { String.format(Locale.getDefault(), "%.1f °C", it / 10.0) } ?: "Unavailable"),
            "Power source" to (session.source ?: "Unknown"),
            "Measurement source" to session.integrationSource,
            "Quality" to "${session.sampleCount} samples · ${session.gapCount} data gaps · ${session.reason}"
        )
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(SESSION_CARD, SESSION_LINE); setPadding(dp(13), dp(11), dp(13), dp(11)) }
        stats.forEach { (key, value) ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(TextView(this).apply { text = key; textSize = 11f; setTextColor(SESSION_MUTED) }, LinearLayout.LayoutParams(0, -2, 0.9f))
            row.addView(TextView(this).apply { text = value; textSize = 11f; setTextColor(SESSION_TEXT); gravity = Gravity.END }, LinearLayout.LayoutParams(0, -2, 1.1f))
            card.addView(row.withTop(dp(7)))
        }
        root.addView(card.withTop(dp(14)))

        root.addView(TextView(this).apply { text = "Current readings"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(SESSION_TEXT) }.withTop(dp(18)))
        root.addView(SessionLineGraph(this, samples.map { it.currentMa }, samples.map { it.gapBefore }, "Battery current (mA)").withTop(dp(8)))
        root.addView(TextView(this).apply { text = "Battery-side power · 1-second average"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(SESSION_TEXT) }.withTop(dp(16)))
        root.addView(SessionLineGraph(this, samples.map { it.oneSecondAveragePowerW }, samples.map { it.gapBefore }, "Power (W · 1s avg)").withTop(dp(8)))
        root.addView(TextView(this).apply { text = "Complete raw sample log"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(SESSION_TEXT) }.withTop(dp(18)))
        val sampleCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(SESSION_CARD, SESSION_LINE)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        sampleCard.addView(TextView(this).apply {
            text = "Every persisted sample remains accessible below. Pages contain up to 300 records; the newest page opens first. The graphs above use up to the latest 20,000 samples for responsiveness."
            textSize = 11f; setTextColor(SESSION_MUTED)
        })
        totalStoredSampleRows = BatteryHealth.sampleRecordCount(this, id)
        samplePageLabel = TextView(this).apply { textSize = 10f; setTextColor(SESSION_ACCENT); typeface = Typeface.DEFAULT_BOLD }
        sampleCard.addView(samplePageLabel.withTop(dp(9)))
        val pageControls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        olderSamplesButton = Button(this).apply {
            text = "Older 300"
            isAllCaps = false
            setOnClickListener { samplePageIndex += 1; refreshSamplePage() }
        }
        newerSamplesButton = Button(this).apply {
            text = "Newer 300"
            isAllCaps = false
            setOnClickListener { samplePageIndex = (samplePageIndex - 1).coerceAtLeast(0); refreshSamplePage() }
        }
        pageControls.addView(olderSamplesButton, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
        pageControls.addView(newerSamplesButton, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
        sampleCard.addView(pageControls.withTop(dp(5)))
        sampleRowsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sampleCard.addView(sampleRowsContainer.withTop(dp(7)))
        root.addView(sampleCard.withTop(dp(8)))
        refreshSamplePage()
        if (totalStoredSampleRows > samples.size) root.addView(TextView(this).apply {
            text = "The graphs use the latest ${samples.size} samples; all $totalStoredSampleRows persisted sample records are available in the paged log above."
            textSize = 10f; setTextColor(SESSION_MUTED)
        }.withTop(dp(7)))
        root.addView(TextView(this).apply {
            text = "Battery-side measurements are not charger-adapter output. A gap marks an interval that was not integrated; missing energy is not guessed. Android and HyperOS may pause background sampling."
            textSize = 11f; setTextColor(SESSION_MUTED)
        }.withTop(dp(14)))
    }

    private fun refreshSamplePage() {
        if (activeSessionId <= 0L || !::sampleRowsContainer.isInitialized) return
        totalStoredSampleRows = BatteryHealth.sampleRecordCount(this, activeSessionId)
        val pageSize = 300
        val pageCount = ((totalStoredSampleRows + pageSize - 1) / pageSize).coerceAtLeast(1)
        samplePageIndex = samplePageIndex.coerceIn(0, pageCount - 1)
        val points = BatteryHealth.samplesPage(this, activeSessionId, pageSize, samplePageIndex)
        val endRecord = (totalStoredSampleRows - samplePageIndex * pageSize).coerceAtLeast(0)
        val firstRecord = (endRecord - points.size + 1).coerceAtLeast(0)
        samplePageLabel.text = if (totalStoredSampleRows == 0) "No raw samples were stored for this session."
            else "Records $firstRecord–$endRecord of $totalStoredSampleRows  ·  Page ${samplePageIndex + 1} of $pageCount"
        olderSamplesButton.isEnabled = samplePageIndex < pageCount - 1
        newerSamplesButton.isEnabled = samplePageIndex > 0
        sampleRowsContainer.removeAllViews()
        if (points.isEmpty()) {
            sampleRowsContainer.addView(TextView(this).apply {
                text = "No sample rows are available on this page."
                textSize = 11f; setTextColor(SESSION_MUTED)
            }.withTop(dp(6)))
            return
        }
        points.forEachIndexed { index, point ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(3), dp(7), dp(3), dp(7))
            }
            val current = point.currentMa?.let { String.format(Locale.getDefault(), "%+.0f mA", it) } ?: "Current unavailable"
            val power = point.oneSecondAveragePowerW?.let { String.format(Locale.getDefault(), "%.2f W (1s avg)", it) } ?: "1s avg power unavailable"
            val voltage = point.voltageV?.let { String.format(Locale.getDefault(), "%.3f V", it) } ?: "Voltage unavailable"
            val temp = point.temperatureC?.let { String.format(Locale.getDefault(), "%.1f °C", it) } ?: "Temperature unavailable"
            row.addView(TextView(this).apply {
                text = "${dateFormat.format(Date(point.sampledAt))}  ·  ${point.level}%${if (point.gapBefore) "  ·  GAP" else ""}"
                textSize = 10f; setTextColor(if (point.gapBefore) 0xFFFFC36B.toInt() else SESSION_TEXT); typeface = Typeface.DEFAULT_BOLD
            })
            row.addView(TextView(this).apply {
                text = "$current  ·  $power\n$voltage  ·  $temp"
                textSize = 10f; setTextColor(SESSION_MUTED)
            }.withTop(dp(3)))
            sampleRowsContainer.addView(row)
            if (index != points.lastIndex) {
                sampleRowsContainer.addView(View(this).apply { setBackgroundColor(SESSION_LINE) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
            }
        }
    }

    private fun powerRangeText(min: Double?, avg: Double?, max: Double?): String {
        if (min == null || avg == null || max == null) return "Unavailable"
        return "${String.format(Locale.getDefault(), "%.2f", min)} / ${String.format(Locale.getDefault(), "%.2f", avg)} / ${String.format(Locale.getDefault(), "%.2f", max)} W"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, stroke: Int) = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.RECTANGLE; cornerRadius = dp(18).toFloat(); setColor(color); setStroke(dp(1), stroke) }
    private fun View.withTop(margin: Int): View = apply { layoutParams = (layoutParams as? ViewGroup.MarginLayoutParams ?: ViewGroup.MarginLayoutParams(-1, -2)).apply { topMargin = margin } }
}

private class SessionLineGraph(
    context: android.content.Context,
    private val values: List<Double?>,
    private val gaps: List<Boolean>,
    private val label: String
) : View(context) {
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SESSION_ACCENT; strokeWidth = dp(2); style = Paint.Style.STROKE }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SESSION_LINE; strokeWidth = dp(1) }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SESSION_MUTED; textSize = dp(10); typeface = Typeface.DEFAULT }
    private fun dp(value: Int): Float = value * resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = dp(42); val right = width - dp(8); val top = dp(12); val bottom = height - dp(22)
        if (right <= left || bottom <= top) return
        canvas.drawText(label, dp(4), dp(10), textPaint)
        for (i in 0..3) {
            val y = top + (bottom - top) * i / 3f
            canvas.drawLine(left, y, right, y, gridPaint)
        }
        val usable = values.filterNotNull().filter { it.isFinite() }
        if (usable.isEmpty()) {
            canvas.drawText("No valid samples", left, (top + bottom) / 2f, textPaint)
            return
        }
        val low = min(0.0, usable.minOrNull() ?: 0.0)
        val high = max(usable.maxOrNull() ?: 0.0, low + 0.0001)
        val span = high - low
        val path = Path()
        var started = false
        values.forEachIndexed { index, value ->
            val x = if (values.size <= 1) left else left + (right - left) * index / (values.size - 1).toFloat()
            if (value == null || !value.isFinite() || (index < gaps.size && gaps[index])) {
                started = false
            } else {
                val y = bottom - ((value - low) / span).toFloat() * (bottom - top)
                if (!started) { path.moveTo(x, y); started = true } else path.lineTo(x, y)
            }
        }
        canvas.drawPath(path, linePaint)
        canvas.drawText(String.format(Locale.getDefault(), "%.2f", high), dp(2), top + dp(4), textPaint)
        canvas.drawText(String.format(Locale.getDefault(), "%.2f", low), dp(2), bottom, textPaint)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height = dp(170).toInt()
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }
}
