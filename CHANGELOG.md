# Pharos changelog

## 1.1.0 — planned release

- Startup and background synchronization share one coordinator. Automatic checks reuse fresh attendance, retry temporary failures, and keep the last valid totals available offline.
- Sync Status starts a new attendance comparison at local day rollover, even while offline.
- Review a proposed semester change before starting a new one. Prior semesters, timetable periods, and attendance records remain available in History.
- Set up timetables manually, from JSON, or from a screenshot. Screenshot import reads printed headers and merged cells on-device, recognizes Lunch, and lets you apply an abbreviation mapping across the screenshot or override one period.
- Rename current subjects once to update the timetable, Dashboard, Statistics, Leave Forecast, and screenshot review. Repair obsolete subject links one period at a time.
- More predictable timetable editing includes common minute choices with full editing available, confirmation for unusual start times, and a default based on the previous period. Deleting periods or copying Monday preserves recorded attendance.
- Forecast whole-day or individual-period absences across several dates. Record a whole day's absences or a holiday in one action, with review and protection for existing records.
- History shows the recorded reason, remarks, and verification explanation separately.
- Backup v3 preserves archived and active data, and v1 and v2 attendance backups remain readable. New JSON backups omit EduPrime login details. Android cloud backup and device transfer exclude local secure preferences.
- The in-app updater handles unavailable downloads and lets you return to the downloaded update after canceling Android's installer.

### Known limitations

- Blurry, cropped, or borderless screenshots may need manual corrections. Review ambiguous subject labels and unusual times before importing.
- EduPrime returns cumulative totals. Pharos can compare two readings across an offline gap, but cannot date each change in that gap.
- Android controls when background work runs. Schedule timing can vary with network and battery restrictions.
- Older backup formats cannot restore fields they never stored. Sign in again on a new installation after importing a backup.
