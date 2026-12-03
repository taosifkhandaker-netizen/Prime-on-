# Prime ON V126 changes

## Hourly app-usage attribution consistency
- Fixed an inconsistency where app rankings and period totals included screen-on portions of app-session gaps, but hourly app-detail cards could omit those same intervals until background compaction completed.
- `hourlyActivityForDate` now splits the same stored, not-yet-compacted app-gap screen intervals into local-hour buckets and adds them to the corresponding app usage lines.
- Existing app lines are updated; missing app lines are created. No extra launches are inferred from gap time, and battery attribution values are left unchanged.
- Gap intervals already compacted into hourly aggregates remain excluded by the existing per-session compaction cursor, preventing double counting.

## Compatibility
- App version: V126 (`versionCode` 3000126).
- Application ID remains `com.usbtracker.local`.
- No database schema migration; all existing database records and preferences are retained.

## Verification and build
- The V125 coverage-independence and V126 hourly-gap source checks passed before their standalone test scripts were excluded from this build-source package.
- Standalone Python test utilities are not required to build or run the Android application.
- Full APK compilation requires JDK 17, Gradle 8.9 and Android SDK Platform 35.
