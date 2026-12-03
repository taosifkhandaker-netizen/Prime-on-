# Remaining Estimated Health and 30-day screen-on runtime

## Health estimates

- `Charging Health` keeps its existing first-threshold / total-session fallback calculation and database fields.
- `Remaining Estimated health` is a separate multi-point Theil-Sen capacity estimate.
- Completed charging and discharging sessions are both evaluated using Android's direct remaining-charge counter against battery SOC.
- A session contributes one sample only when the fit is quality-accepted, has at least five distinct SOC levels spanning at least 20 percentage points, and meets the currently selected verification threshold.
- The display estimate is the median of eligible per-session estimates in the rolling 60-day window. Charge and discharge sample counts are shown separately.
- `Combined Health` retains its existing calculation from the independent Charging Health and discharging-direction medians.

## Screen-on time at 100%

- Full-charge screen-on runtime uses the pooled `Remaining Estimated health` capacity, current fresh battery voltage, and screen-on device-energy average over the rolling last 30 days.
- The regular `Screen-on remaining` prediction still uses today's screen-on energy average.
- Whole-device screen-on energy intervals are retained for 30 days. These are collected only during unplugged discharge sampling; charging time is not mixed into screen-on discharge power.
- Intervals already deleted by older builds cannot be reconstructed. The 30-day history therefore fills progressively after this version is installed.

## Database and backup

- Battery Health database schema is version 9.
- Backup restore now migrates schemas 7 and 8 forward through schema 9 and accepts schema 9 backups.

## Source checks

Run from the project root:

```bash
python tools/v104_6_11_remaining_estimated_health_runtime_tests.py
python tools/v104_6_11_gap_attribution_tests.py
```
