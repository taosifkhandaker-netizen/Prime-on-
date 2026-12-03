# Prime ON V125 changes

## App usage coverage behavior
- Removed coverage-verification gating from every app-usage history breakdown: hourly, daily, monthly, yearly and lifetime/date-range views.
- All stored app-usage records contribute to displayed totals regardless of whether the monitoring-coverage status is VERIFIED, PARTIAL or UNKNOWN. Archived per-app daily records are also included in rankings and calendar totals, including a stored record for the current day when present; they remain daily-only because their original hourly distribution is not available.
- Empty buckets display `No usage recorded`; they are not converted into verified zero-usage claims. Future hours remain marked as not elapsed.
- The main hourly activity timeline displays every recorded app usage value without replacing it with `usage unknown` or `total unknown` based on coverage status.
- Coverage and permission records remain stored for diagnostics. Battery-energy estimates retain their own valid-sample and attribution requirements because those are separate measurements, not app-usage coverage gates.

## Compatibility
- App version: V125 (`versionCode` 3000125).
- Application ID remains `com.usbtracker.local`.
- No database schema migration; existing history and preferences are retained.
