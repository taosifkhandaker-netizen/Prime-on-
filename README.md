# Prime ON V128 — App-specific hourly usage recovery

## V128
- Version code: `3000128`; application ID remains `com.usbtracker.local`.
- Screen On History remains unchanged: device-level screen-on hours already use their own screen-session aggregates.
- Per-app hourly detail now checks every app whose canonical daily foreground total exceeds its displayed hourly total, not only apps with a legacy daily-archive row.
- When Android still retains timestamped UsageEvents, missing per-app hour placement is reconstructed from those actual events and split at local-hour boundaries.
- Recovery is display-only, cached briefly, merged without adding overlapping intervals twice, and capped at the exact daily shortfall. It does not write to SQLite or change totals, launches, or battery attribution.
- If Android has discarded the timestamped events, the UI reports the amount of foreground time that still has no recoverable hourly timestamp instead of presenting it as verified zero use.
- No database schema migration.

## V127
- Version code: `3000127`; application ID remains `com.usbtracker.local`.
- Where a daily-only per-app archive has no hourly timestamps, the app now attempts to recover hour placement from Android `UsageEvents` for that selected date.
- Recovered durations are display-only, cached briefly, and are not written into SQLite or added to daily totals a second time.
- When Android no longer retains the timestamped events, hourly cards say `Hourly detail unavailable` instead of incorrectly claiming `No usage recorded` or `0 launches recorded`. The original daily total and launch count remain visible.
- Battery-attributed time, mAh, Joules and power remain independent of foreground usage. No database schema migration is introduced.

## V126
- Version code: `3000126`; application ID remains `com.usbtracker.local`.
- Hourly app-detail cards now include screen-on portions of app-session gaps consistently with app rankings and period totals. Already-compacted gap intervals are not counted again.

## V125
- Version code: `3000125`; application ID remains `com.usbtracker.local`.
- Removed coverage-verification gating from app usage history. All stored app records participate in displayed totals across hourly, daily, monthly, yearly, lifetime and date-range views.
- Coverage remains available as diagnostic metadata only. No database schema migration is introduced.

## V123
- Version code: `3000123`; application ID remains `com.usbtracker.local`.
- Release identity update only. Retains the V104.6.11 functionality, including Remaining Estimated Health and inter-session gap attribution.

## V104.6.11
- Version code: `2600221`; application ID remains `com.usbtracker.local`.
- Replaced the fixed one-extra-battery-sample policy with **unbounded inter-session gap attribution**. For every battery interval, the app timeline is partitioned into actual foreground-session slices and the gap following each ended session. Each uncovered gap slice is assigned to the ended session until the next foreground session starts.
- Applies to app-attributed mAh, Joules, battery-attribution duration, matched app-battery aggregates, app power intervals/streaks and session-level battery estimates. The whole-device discharge measurement remains its independent device-level measurement.
- App screen-time totals now include only the screen-on portions of an inter-session gap, using the recorded screen-session intervals. Screen-off time is never added to app screen time.
- Gap attribution is allocated proportionally within measured battery intervals and local-hour segments. Active foreground sessions take precedence over any legacy overlapping gap; intervals are split at session boundaries so an interval cannot be attributed twice. No measurements are fabricated when Android provides no valid discharge or screen-on data.
- Gap screen-time is compacted into hourly app aggregates with a per-session cursor so it is not added twice. The cursor advances only after the screen-on gap has actually been written; app-session close events never skip pending gap screen time. The screen-time reader and compactor use the same active-first/latest-ended ownership resolver as battery attribution, preventing double credit from overlapping legacy gap metadata. Date-range history clearing also treats a selected date intersecting an attribution gap as an overlap with its owning session, applying the previously approved whole-session deletion policy.
- Added SQLite schema version 20 and a staged-backup migration for the gap-boundary and screen-compaction fields. Legacy one-sample tail columns remain for existing database/backup compatibility only; the active attribution code no longer reads or writes a tail entitlement.
- Retained V104.6.10 Clear Selected Dates, full-clear coverage, foreground synchronization coordinator, live UI behavior and all unrelated features unchanged.

## V104.6.10
- Version code: `2600220`; application ID remains `com.usbtracker.local`.
- Added **Clear Selected Dates** under Settings → Clear tracking history. Start/end dates are inclusive local calendar dates, followed by a deletion preview and confirmation.
- Date-range deletion removes the selected date's daily/hourly usage and battery aggregates, sampled device/app energy intervals, event records, battery-health records and charging/power-source sessions. USB peripheral connection/disconnection history, permissions and settings remain untouched.
- Retained app, screen, charging and battery-health sessions that overlap the selected dates are deleted as whole sessions. The preview identifies sessions crossing the selected boundaries. Older app/screen sessions already compacted into hourly/daily aggregates can only be cleared at the aggregate-bucket level because the individual session records no longer exist.
- Full Clear Tracking History now also removes the device and app energy-interval tables, which were previously omitted from the full-clear table list.
- Added a shared foreground-attribution coordinator. Accessibility app-focus and screen transitions, UsageEvents transitions, boot recovery, and battery sampling now serialize through the same coordinator. Battery sampling first requests a fresh foreground reconciliation (UsageEvents fallback when Accessibility is unavailable), then records and allocates the physical battery interval against the reconciled session timeline.
- When foreground reconciliation cannot be confirmed, the battery sample is skipped and the previous battery baseline is preserved for retry. The existing tail-sample allocation policy and database schema are unchanged.
- The synchronization applies to foreground-dependent app mAh, app Joules, matched hourly app/device battery allocations, app power intervals/streaks, per-session attribution duration and session resolution. Whole-device discharge measurement remains its independent measurement; only its allocation among foreground apps is synchronized.
- Live foreground session duration and floating-timer updates remain independent of session completion. No prediction formulas, battery-health estimation algorithms, or unrelated UI/features were changed.

## V104.6.9
- Version code: `2600219`; application ID remains `com.usbtracker.local`.
- Added optional **Mode 4 · Discharge Session Meter**, controlled from **Settings → Floating timer → Optional Mode 4 · Discharge Session Meter**. It is disabled by default.
- When enabled, Mode 4 joins the floating-timer tap cycle. The available cycle is Mode 1 → Mode 2 → Mode 3 (only while the existing mAh Meter is active) → Mode 4 (only while its Settings toggle is enabled) → Mode 1.
- Mode 4 displays four rows from the current physical discharge session:
  1. mAh used during the active discharging session.
  2. Screen-on time accumulated during that same session.
  3. Average whole-device battery power from valid consecutive current × voltage observations in that session.
  4. Estimated remaining time from the current remaining battery energy divided by that session's average measured power.
- The session power ledger uses trapezoidal integration of the absolute battery-current magnitude and battery voltage between consecutive samples. Only positive, finite readings with intervals from 1 ms through 10 seconds and no recorded gap are accepted. Unobserved/long gaps are excluded rather than filled with invented energy. This is stored in separate `discharge_energy_wh`, `discharge_power_observed_ms`, and `discharge_power_interval_count` columns; the pre-existing `energy_wh` accounting is not repurposed.
- A Mode 4 runtime estimate requires an active discharging session, fresh battery telemetry (maximum age 30 seconds), a valid remaining-charge counter and voltage, at least 120 seconds of valid power-observation coverage, and at least two valid measured intervals. Until then it displays `Learning`; while externally powered it displays `Charging`; without an active discharge session it displays `Waiting for discharge`.
- The Battery Health SQLite database is upgraded additively from schema version 7 to 8. The still-active discharge session is backfilled from already-persisted samples on upgrade, where possible. No app-attribution allocation or historical user records are rewritten.
- Mode 1, Mode 2, Mode 3, existing Mode 3 activation/deactivation gesture, timer position/appearance, and package identity are preserved.

## Mode 4 calculation

For each valid consecutive sample pair:

`P0_W = abs(current0_mA) × voltage0_V / 1000`

`P1_W = abs(current1_mA) × voltage1_V / 1000`

`Pmean_W = (P0_W + P1_W) / 2`

`Einterval_Wh = Pmean_W × interval_ms / 3,600,000`

`Psession_avg_W = sum(valid Einterval_Wh) / (sum(valid interval_ms) / 3,600,000)`

`Eremaining_Wh = remaining_charge_mAh × current_voltage_V / 1000`

`Mode4_remaining_time_ms = Eremaining_Wh / Psession_avg_W × 3,600,000`

The prediction assumes future consumption is comparable to the battery-power intervals measured during the current discharge session. It is an estimate, not a guaranteed shutoff time. Because the screen-off discharge service intentionally does not continuously wake the device to poll, only valid observed intervals contribute to the average; long/unobserved gaps are excluded.

## Build requirements

- JDK 17
- Gradle 8.9
- Android SDK Platform 35 and Android Build Tools 35.0.0
- Android Gradle Plugin 8.7.3 and Kotlin Android plugin 2.0.21 are declared by the project and resolved during Gradle sync.

This source package intentionally excludes standalone Python test utilities. They are not required by the Android application build. The project also has no `src/test` or `src/androidTest` source set.

## Build the debug APK

Open the extracted `Prime-ON-Android-V128` folder as an existing Gradle project in Android Studio or a compatible Android IDE, allow Gradle sync to complete, then run:

```bash
gradle --no-daemon assembleDebug
```

The debug APK is generated at:

`app/build/outputs/apk/debug/app-debug.apk`

The project does not include a Gradle Wrapper; use a local Gradle 8.9 installation or your IDE's configured Gradle distribution.

## Build identity

- Application ID: `com.usbtracker.local`
- Version name: `V128`
- Version code: `3000128`
- Minimum Android version: API 26 (Android 8.0)
- Compile SDK: API 35
- Target SDK: API 33
