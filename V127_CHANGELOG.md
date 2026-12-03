# Prime ON V127 changes

## Legacy daily app usage in hourly cards
- Fixed the misleading case where the app had a valid daily per-app total and launch count, as well as battery-attribution data, but its hourly cards displayed `No usage recorded` and `0 launches recorded`.
- For daily-only archived app totals that lack stored timestamps, the hourly reader now queries Android `UsageStatsManager.queryEvents()` for the selected local date and reconstructs foreground intervals from `ACTIVITY_RESUMED` / `ACTIVITY_PAUSED` (or the legacy foreground/background event pair).
- Screen-interactive events are honored when Android supplies them. When they are omitted by the device firmware, a resumed activity is treated as evidence that the display is interactive; an explicit screen-off event closes the interval.
- Reconstructed intervals are split at actual local-hour boundaries and merged with existing hourly lines using the greater per-hour duration, not addition, to avoid double-counting overlapping sources.
- Reconstructed values are display-only and cached for 20 seconds. They are not written to SQLite and do not change daily/monthly/yearly/lifetime totals, launch counts, battery attribution, mAh, Joules or power calculations.
- If Android no longer retains timestamped events or Usage Access is unavailable, hourly cards show `Hourly detail unavailable` rather than reporting a false zero. The original daily app total and launch count remain visible.
- Corrected the current-day legacy-record scope check: a selected current day is recognized when its start is within the requested period, even though the period ends at the current time rather than the next midnight.

## Compatibility
- App version: V127 (`versionCode` 3000127).
- Application ID remains `com.usbtracker.local`.
- No database schema migration; existing database records and settings are retained.
- Previous V125 coverage-independence and V126 app-gap attribution changes are preserved.

## Verification and build
- Static source-contract checks verify event-based recovery, local-hour splitting, display-only merging, brief caching, current-day legacy recognition, and non-zero/unavailable UI states.
- Full APK compilation requires JDK 17, Gradle 8.9 and Android SDK Platform 35 with Build Tools 35.0.0.
