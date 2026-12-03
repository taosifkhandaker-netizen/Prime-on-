# Prime ON V124 changes

## Screen-time history
- Screen On History displays available recorded screen-on durations without requiring coverage verification.
- Empty periods are shown as `No recorded time`; missing measurements are not reconstructed.
- The 24H hourly profile averages across every calendar date from the earliest available tracking/screen-time evidence through today. Dates with no stored screen-on intervals contribute zero recorded time to the average.
- Coverage records remain stored for diagnostics and other analyses; they no longer gate screen-time display or the 24H day denominator.

## Refresh behavior
- A global, icon-only refresh control is available at the upper-right corner on every dashboard destination. It refreshes the visible page and requests fresh UsageEvents data where applicable.
- General automatic UI refresh is optional and is off by default. The Settings page contains an on/off switch named `Enable automatic UI refresh`.
- When the switch is off, background monitoring, usage collection, battery sampling, USB tracking, and service recovery continue. Only automatic dashboard rendering is disabled.
- Live Battery Health remains automatically updated while its Health section is visible, regardless of the general UI refresh switch.

## Compatibility
- App version: V124 (`versionCode` 3000124).
- No database schema migration was introduced.
- The UI auto-refresh preference is stored in the existing `usb_counter_settings` preferences file, which is already included in the app's preferences backup.
