package com.usbtracker.local

/**
 * Produces conservative battery-runtime estimates using measured workload averages. Daily
 * screen-on runtime and current-app runtime remain current-day estimates; full-charge screen-on
 * runtime uses the rolling 30-day screen-on device-energy average and pooled remaining health.
 * Current-app runtime is based on today's energy/charge attribution for the currently foreground
 * package.
 * It never polls hardware or changes the app-attribution allocation.
 */
object RuntimePredictionEngine {
    const val MIN_OBSERVATION_MS = 120_000L
    const val MAX_TELEMETRY_AGE_MS = 30_000L
    private const val MIN_VALID_POWER_W = 0.05
    private const val MIN_VALID_RATE_MAH_PER_HOUR = 1.0
    private const val MIN_VALID_MAH = 0.01
    private const val MIN_VALID_CAPACITY_MAH = 500.0

    enum class Status {
        READY, LEARNING, CHARGING, WAITING_FOR_DISCHARGE, UNAVAILABLE, NO_FOREGROUND_APP, CAPACITY_NOT_READY
    }

    enum class Source {
        TODAY_SCREEN_ON_ENERGY,
        TODAY_APP_ENERGY,
        TODAY_APP_MAH,
        LAST_30_DAYS_FULL_CAPACITY_ENERGY,
        MODE3_SCREEN_ON_ENERGY,
        CURRENT_DISCHARGE_SESSION_POWER
    }

    data class Prediction(
        val remainingMillis: Long?,
        val status: Status,
        val source: Source? = null,
        val coverageMillis: Long = 0L,
        val sampleCount: Int = 0
    ) {
        fun displayValue(formatter: (Long) -> String): String =
            remainingMillis?.let(formatter) ?: when (status) {
                Status.LEARNING -> "Learning"
                Status.CHARGING -> "Charging"
                Status.WAITING_FOR_DISCHARGE -> "Waiting for discharge"
                Status.NO_FOREGROUND_APP -> "No active app"
                Status.CAPACITY_NOT_READY -> "Awaiting remaining Estimated health"
                Status.UNAVAILABLE -> "—"
                Status.READY -> "—"
            }
    }

    /** Uses today's screen-on device energy average only; no recent-window or session fallback. */
    fun predictScreenOn(
        telemetry: BatteryTelemetry?,
        now: Long,
        todayScreenOnPower: UsageAnalyticsDb.PowerAverage?
    ): Prediction = predictScreenOnFromPower(
        telemetry, now, todayScreenOnPower, Source.TODAY_SCREEN_ON_ENERGY
    )

    /**
     * Mode 3 normalized remaining time: uses whole-device screen-on energy only from the
     * persisted Mode 3 activation baseline (rolled to local midnight while Mode 3 stays active).
     * It shares the same battery freshness, discharge-state, two-minute and two-sample guards.
     */
    fun predictMode3NormalizedScreenOn(
        telemetry: BatteryTelemetry?,
        now: Long,
        mode3ScreenOnPower: UsageAnalyticsDb.PowerAverage?
    ): Prediction = predictScreenOnFromPower(
        telemetry, now, mode3ScreenOnPower, Source.MODE3_SCREEN_ON_ENERGY
    )

    private fun predictScreenOnFromPower(
        telemetry: BatteryTelemetry?,
        now: Long,
        screenOnPower: UsageAnalyticsDb.PowerAverage?,
        source: Source
    ): Prediction {
        val battery = validDischargingBattery(telemetry, now) ?: return dischargeBatteryFailure(telemetry, now)
        val remainingMah = battery.chargeCounterMah ?: return Prediction(null, Status.UNAVAILABLE)
        val voltage = validVoltage(battery.voltageV) ?: return Prediction(null, Status.UNAVAILABLE)
        val power = usablePower(screenOnPower) ?: return Prediction(null, Status.LEARNING)
        val remainingWh = remainingMah * voltage / 1000.0
        val duration = durationFromEnergy(remainingWh, power.watts) ?: return Prediction(null, Status.LEARNING)
        return Prediction(
            duration,
            Status.READY,
            source,
            power.coverageMillis,
            power.sampleCount
        )
    }

    /**
     * Mode 4: predicts from the active physical discharge session only. Its average power is
     * integrated from valid consecutive battery current×voltage samples in BatteryHealth's
     * separate discharge-energy ledger. No daily, normalized, or app-attributed fallback is used.
     */
    fun predictCurrentDischargeSession(
        telemetry: BatteryTelemetry?,
        now: Long,
        sessionKind: String?,
        sessionAveragePowerW: Double?,
        powerCoverageMillis: Long,
        powerSampleCount: Int
    ): Prediction {
        if (sessionKind != "DISCHARGE") {
            val fresh = validTelemetry(telemetry, now)
            return Prediction(
                null,
                if (fresh?.plugged == true) Status.CHARGING else Status.WAITING_FOR_DISCHARGE,
                Source.CURRENT_DISCHARGE_SESSION_POWER,
                powerCoverageMillis.coerceAtLeast(0L),
                powerSampleCount.coerceAtLeast(0)
            )
        }
        val battery = validDischargingBattery(telemetry, now) ?: return dischargeBatteryFailure(telemetry, now)
        val remainingMah = battery.chargeCounterMah ?: return Prediction(null, Status.UNAVAILABLE)
        val voltage = validVoltage(battery.voltageV) ?: return Prediction(null, Status.UNAVAILABLE)
        if (powerCoverageMillis < MIN_OBSERVATION_MS || powerSampleCount < 2) {
            return Prediction(
                null, Status.LEARNING, Source.CURRENT_DISCHARGE_SESSION_POWER,
                powerCoverageMillis.coerceAtLeast(0L), powerSampleCount.coerceAtLeast(0)
            )
        }
        val watts = sessionAveragePowerW?.takeIf { it.isFinite() && it >= MIN_VALID_POWER_W }
            ?: return Prediction(
                null, Status.LEARNING, Source.CURRENT_DISCHARGE_SESSION_POWER,
                powerCoverageMillis, powerSampleCount
            )
        val remainingWh = remainingMah * voltage / 1000.0
        val duration = durationFromEnergy(remainingWh, watts) ?: return Prediction(null, Status.LEARNING)
        return Prediction(
            duration, Status.READY, Source.CURRENT_DISCHARGE_SESSION_POWER,
            powerCoverageMillis, powerSampleCount
        )
    }

    /**
     * Uses all valid current-day attributed use for the currently foreground package.
     * Daily app energy is preferred; today's reconciled mAh/time totals are the fallback.
     * It deliberately does not require the current foreground session itself to last 2 minutes:
     * the approved measurement window is today's accumulated use of this same package.
     */
    fun predictCurrentApp(
        telemetry: BatteryTelemetry?,
        now: Long,
        packageName: String?,
        todayAppUsage: UsageAnalyticsDb.AppBatteryUsage?
    ): Prediction {
        if (packageName.isNullOrBlank()) return Prediction(null, Status.NO_FOREGROUND_APP)
        val battery = validDischargingBattery(telemetry, now) ?: return dischargeBatteryFailure(telemetry, now)
        val remainingMah = battery.chargeCounterMah ?: return Prediction(null, Status.UNAVAILABLE)
        val voltage = validVoltage(battery.voltageV) ?: return Prediction(null, Status.UNAVAILABLE)
        val remainingWh = remainingMah * voltage / 1000.0
        val usage = todayAppUsage ?: return Prediction(null, Status.LEARNING)

        val appPower = if (usage.energySampleCount >= 2 &&
            usage.energyAttributionMillis >= MIN_OBSERVATION_MS &&
            usage.consumedJoules.isFinite() && usage.consumedJoules > 0.000001) {
            val watts = usage.consumedJoules / (usage.energyAttributionMillis / 1_000.0)
            watts.takeIf { it.isFinite() && it >= MIN_VALID_POWER_W }
        } else null

        if (appPower != null) {
            val duration = durationFromEnergy(remainingWh, appPower)
            if (duration != null) {
                return Prediction(
                    duration,
                    Status.READY,
                    Source.TODAY_APP_ENERGY,
                    usage.energyAttributionMillis,
                    usage.energySampleCount
                )
            }
        }

        if (usage.sampleCount >= 2 &&
            usage.batteryAttributionMillis >= MIN_OBSERVATION_MS &&
            usage.consumedMah.isFinite() && usage.consumedMah >= MIN_VALID_MAH) {
            val rateMahPerHour = usage.consumedMah / (usage.batteryAttributionMillis / 3_600_000.0)
            val duration = durationFromCharge(remainingMah, rateMahPerHour)
            if (duration != null) {
                return Prediction(
                    duration,
                    Status.READY,
                    Source.TODAY_APP_MAH,
                    usage.batteryAttributionMillis,
                    usage.sampleCount
                )
            }
        }
        return Prediction(null, Status.LEARNING)
    }

    /**
     * Predicts continuous screen-on runtime at full charge using the verified pooled remaining
     * Estimated health capacity (mAh) and the rolling 30-day screen-on device-energy average.
     * This is independent of whether the phone is currently charging; only a fresh voltage
     * reading is needed to convert the capacity estimate to Wh.
     */
    fun predictFullBatteryScreenOn(
        telemetry: BatteryTelemetry?,
        now: Long,
        remainingEstimatedHealthCapacityMah: Double?,
        last30DaysScreenOnPower: UsageAnalyticsDb.PowerAverage?
    ): Prediction {
        val capacityMah = remainingEstimatedHealthCapacityMah
            ?.takeIf { it.isFinite() && it >= MIN_VALID_CAPACITY_MAH }
            ?: return Prediction(null, Status.CAPACITY_NOT_READY)
        val reading = validTelemetry(telemetry, now) ?: return Prediction(null, Status.UNAVAILABLE)
        val voltage = validVoltage(reading.voltageV) ?: return Prediction(null, Status.UNAVAILABLE)
        val power = usablePower(last30DaysScreenOnPower) ?: return Prediction(null, Status.LEARNING)
        val fullEnergyWh = capacityMah * voltage / 1000.0
        val duration = durationFromEnergy(fullEnergyWh, power.watts) ?: return Prediction(null, Status.LEARNING)
        return Prediction(
            duration,
            Status.READY,
            Source.LAST_30_DAYS_FULL_CAPACITY_ENERGY,
            power.coverageMillis,
            power.sampleCount
        )
    }

    private data class UsablePower(
        val watts: Double,
        val coverageMillis: Long,
        val sampleCount: Int
    )

    private fun usablePower(average: UsageAnalyticsDb.PowerAverage?): UsablePower? {
        if (average == null || average.coverageMillis < MIN_OBSERVATION_MS || average.sampleCount < 2) return null
        val watts = average.watts?.takeIf { it.isFinite() && it >= MIN_VALID_POWER_W } ?: return null
        return UsablePower(watts, average.coverageMillis, average.sampleCount)
    }

    private fun validTelemetry(telemetry: BatteryTelemetry?, now: Long): BatteryTelemetry? {
        val reading = telemetry ?: return null
        if (now < reading.sampledAt || now - reading.sampledAt > MAX_TELEMETRY_AGE_MS) return null
        return reading
    }

    private fun validDischargingBattery(telemetry: BatteryTelemetry?, now: Long): BatteryTelemetry? {
        val reading = validTelemetry(telemetry, now) ?: return null
        if (reading.plugged) return null
        if (reading.chargeCounterMah?.let { it.isFinite() && it > 0.0 } != true) return null
        return reading
    }

    private fun validVoltage(voltage: Double?): Double? =
        voltage?.takeIf { it.isFinite() && it > 0.5 }

    private fun dischargeBatteryFailure(telemetry: BatteryTelemetry?, now: Long): Prediction = when {
        telemetry != null && now >= telemetry.sampledAt &&
            now - telemetry.sampledAt <= MAX_TELEMETRY_AGE_MS && telemetry.plugged ->
            Prediction(null, Status.CHARGING)
        else -> Prediction(null, Status.UNAVAILABLE)
    }

    private fun durationFromEnergy(remainingWh: Double, watts: Double): Long? {
        if (!remainingWh.isFinite() || remainingWh <= 0.0 || !watts.isFinite() || watts < MIN_VALID_POWER_W) return null
        val millis = remainingWh / watts * 3_600_000.0
        return millis.takeIf { it.isFinite() && it > 0.0 && it <= Long.MAX_VALUE.toDouble() }?.toLong()
    }

    private fun durationFromCharge(remainingMah: Double, rateMahPerHour: Double): Long? {
        if (!remainingMah.isFinite() || remainingMah <= 0.0 ||
            !rateMahPerHour.isFinite() || rateMahPerHour < MIN_VALID_RATE_MAH_PER_HOUR) return null
        val millis = remainingMah / rateMahPerHour * 3_600_000.0
        return millis.takeIf { it.isFinite() && it > 0.0 && it <= Long.MAX_VALUE.toDouble() }?.toLong()
    }
}
