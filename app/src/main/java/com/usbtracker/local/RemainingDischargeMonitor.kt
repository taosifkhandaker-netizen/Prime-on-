package com.usbtracker.local

import android.content.Context
import android.os.PowerManager
import java.time.Instant
import java.time.ZoneId

/** Independent whole-device discharge accounting from Android's remaining-charge counter. */
object RemainingDischargeMonitor {
    private const val MAX_INTERVAL_MS = 48L * 60L * 60L * 1000L
    private const val MAX_DELTA_MAH = 15000.0
    fun sample(context: Context, reading: BatteryTelemetry? = BatteryTelemetryEngine.latest()) {
        val r = reading ?: return
        val counter = r.chargeCounterMicroAh ?: return
        val screenOn = try { (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive } catch (_: Exception) { true }
        val db = UsageAnalyticsDb(context)
        try {
            val prev = db.remainingDischargeBaseline()
            val current = UsageAnalyticsDb.RemainingDischargeBaseline(r.sampledAt, r.elapsedRealtimeMs, counter, screenOn, r.plugged)
            if (prev == null) { db.saveRemainingDischargeBaseline(current); return }
            val elapsed = r.elapsedRealtimeMs - prev.elapsedRealtimeMs
            val delta = (prev.chargeCounterUah - counter) / 1000.0
            if (prev.plugged || r.plugged || elapsed <= 0L || elapsed > MAX_INTERVAL_MS || delta <= 0.0 || delta > MAX_DELTA_MAH || !delta.isFinite()) {
                db.saveRemainingDischargeBaseline(current); return
            }
            // Screen broadcasts trigger boundary samples. The interval ending at the
            // screen-off boundary is predominantly on-screen; the interval ending at
            // the first post-wake sample is predominantly off-screen. Classify using
            // both endpoints instead of treating every mixed-state interval as off-screen.
            val offScreen = when {
                prev.screenOn && !screenOn -> false
                !prev.screenOn && screenOn -> true
                else -> !screenOn
            }
            val first = prev.sampledAt; val last = r.sampledAt
            if (last <= first) { db.saveRemainingDischargeBaseline(current); return }
            val zone = ZoneId.systemDefault(); var cursor = first
            while (cursor < last) {
                val hour = Instant.ofEpochMilli(cursor).atZone(zone).withMinute(0).withSecond(0).withNano(0).toInstant().toEpochMilli()
                val segmentEnd = minOf(last, hour + 3_600_000L)
                val part = delta * (segmentEnd - cursor).toDouble() / (last - first).toDouble()
                db.addRemainingDischargeHourly(hour, if (offScreen) 0.0 else part, if (offScreen) part else 0.0, 1, cursor, segmentEnd)
                cursor = segmentEnd
            }
            db.saveRemainingDischargeBaseline(current)
        } finally { db.close() }
    }
    fun resetBaseline(context: Context) { val r = BatteryTelemetryEngine.sample(context) ?: return; sample(context, r) }
}
