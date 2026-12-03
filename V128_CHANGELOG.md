# Prime ON V128 changes

## Per-app hourly usage reconciliation
- Confirmed that device-level Screen On History and app-specific foreground usage are separate aggregation paths; Screen On History remains unchanged.
- Expanded Android UsageEvents recovery from only legacy daily-archive packages to every app whose canonical daily foreground total exceeds the hourly detail returned for that date.
- The daily total is compared against the same hourly data model displayed by the detail screen, so the fallback is invoked only for a real per-app discrepancy.
- Timestamped foreground events are reconstructed into actual local clock-hour buckets. Recovery is display-only, cached briefly, and does not write reconstructed rows to SQLite.
- Per-hour values are merged by the greater source, not summed. The total additional recovered amount is capped at the missing daily total, preventing overlap or replay from inflating usage.
- Residual unplaced time is displayed as a duration with an explicit note that Android did not provide recoverable hourly timestamps.
- Existing per-app battery attribution (mAh, Joules, on-battery duration and power) is untouched.

## Compatibility
- App version: V128 (`versionCode` 3000128).
- Application ID remains `com.usbtracker.local`.
- No database schema migration; previous V125, V126 and V127 changes are retained.

## Verification
- Source-contract checks cover all-app discrepancy detection, timestamp-event recovery, local-hour splitting, capped/non-additive merging, display-only behavior, and residual-time wording.
- APK compilation still requires JDK 17, Gradle 8.9 and Android SDK Platform 35 with Build Tools 35.0.0.
