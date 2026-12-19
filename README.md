# PHAROS

Pharos is a smart academic companion designed for students to monitor, analyze, and forecast their attendance with precision. It integrates seamlessly with the EduPrime portal, providing an offline-first experience with robust synchronization and goal-based analysis.

## Overview

Pharos solves the problem of unreliable attendance tracking by bridging the gap between manual student logs and official portal records. It allows students to plan their absences, verify their records against official data, and stay on track with their academic goals.

## Features

### Attendance Management
*   **Class-Level Tracking**: Mark attendance for individual periods as **Present**, **Absent**, or **Bunk**.
*   **Special Situations**: Record Sports, College Event, Hackathon, Volunteer and other available statuses with optional remarks.
*   **Whole-Day Actions**: On the Dashboard, choose **Absent All Day** or **Holiday All Day** and review the date and period count before confirming. The review lists eligible changes, replaceable records and protected records. Verified attendance, special situations, records with remarks and existing duplicate records are protected. Holiday contributes no attendance units.
*   **Preview Mode**: View and edit attendance for any day of the week via the Dashboard weekday selector.

### Leave Forecast
*   Select one or more dates on the calendar. A newly selected date starts as a whole-day absence. Choose a date to adjust individual eligible periods or use **Select All** and **Clear All** for that date. Schedule-only events can appear for context.
*   The forecast starts with valid cached EduPrime totals and assumes attendance for unselected eligible periods through the last selected date. It skips finished periods, periods already covered by the cache date and time, and periods with a local record. Archived and non-attendance periods contribute no units.
*   Laboratories and other extended periods use the duration rule below. Overall percentages use total attended and conducted units. A subject with zero conducted units shows no current percentage. Affected subjects show current and projected results, with a warning below the existing 75% minimum.
*   The forecast does not write attendance, request synchronization or send notifications.

### Intelligent Synchronization
*   **Smart Sync**: Startup, foreground return, and validated reconnects check the latest manual, foreground, or worker success. Automatic sync skips when that success is no more than 15 minutes old. Manual sync can still refresh on demand.
*   **Background Sync**: Android WorkManager schedules hourly checks, subject to Android's network and battery restrictions. Transient failures get up to three attempts per periodic run with exponential backoff. The first temporary failure is silent, and a subsequent success clears outdated sync failure alerts.
*   **Offline Cache**: Failed or unrecognized portal responses leave the last valid cumulative attendance and successful sync times intact. Overlapping triggers share one sync coordinator.
*   **Daily Comparison**: Sync Status clears the previous comparison at local day rollover, including offline, and uses the last valid cache as the new baseline. **Attendance Changes** compares two portal readings. It cannot date individual changes across an offline gap. Dismissing a comparison preserves the separate verification snapshot and attendance history.

### Statistics & Analysis
*   **Overall Summary**: Cached EduPrime totals power "Safe Leave" and "Classes Needed". Local absent and holiday period counts update separately as you record attendance.
*   **Threshold Awareness**: Clear visual indicators for the 75% danger threshold and 80% safety target.
*   **Subject Breakdown**: Detailed per-subject statistics including raw counts and risk levels.

### Semester Changes
* If a validated response reports a different semester ID, Pharos asks you to review the proposed semester change. When the portal supplies no usable ID, a subject list with both additions and removals requires review. An unchanged list or an addition alone does not trigger a transition. A smaller or inconsistent list leaves the last valid cache in place.
* Compare the two subject lists before choosing **Start New Semester**. Use **Review Later** if EduPrime is still changing its data. The existing semester stays active, and the same proposal can be reopened from **System Sync**.
* Starting a new semester archives the prior timetable, subject names and codes, verification snapshots, and cumulative totals. Previous attendance records remain in **History**. Dashboard, Statistics, and Leave Forecast switch to the new semester. Set up its timetable manually, with screenshot review, or by importing JSON. Existing credentials and preferences are retained.

### Subject Names and Timetable Setup

* Open **Timetable Setup → Subjects** to name or rename an active subject. Pharos matches the EduPrime code and updates the name in the timetable, Dashboard, Statistics, Leave Forecast, and screenshot review. Existing period times and attendance associations stay linked. Sync preserves confirmed names.
* The selector lists current subjects once per code, including current non-attendance subjects. If a saved period still points to an obsolete or archived subject, tap **Choose an active subject** and correct that period. When its subject changes, any recorded attendance stays with the original subject in History.
* JSON import uses current subject codes and preserves their saved names. Unknown codes in a synced semester need a corrected file. An offline timetable can add new codes after explicit review.
* The start and end pickers retain the hour wheel and AM/PM. Minutes default to **00** and **40**. Use **Edit Minutes** for **00–59**. A selected custom minute stays available when returning to common minutes.
* Manual subjects and events that start before **09:00 AM** or after **06:00 PM** require confirmation. Screenshot review flags affected periods, and JSON import presents one review for the batch. Imported times are kept as supplied.
* A new period starts at the latest valid end time on the selected day in the active semester, including schedule-only events. It defaults to one hour. Empty days start at **09:00 AM**. If an hour would cross midnight, choose a valid end time or adjust the start. Editing a period keeps its saved times.
* Use the trash icon beside a period and confirm **Delete Period**. A period with no attendance records is deleted. A period with attendance is removed from the active schedule and kept in History with its subject name, status, and verification details. **Copy Mon** asks before replacing a day and applies the same history protection. Neither action changes EduPrime totals.

### Import a Timetable Screenshot

* In **Timetable Setup → Import Screenshot**, pick an image that includes the weekday labels and time headers. On-device ML Kit reads the text. The importer uses the header clocks and visible grid lines to reconstruct periods, including multi-column classes and a Lunch cell shared by several days.
* **Scan Summary** shows detected days, columns, entries and unresolved mappings. Correct a missing or inaccurate time column once to update the linked periods. A period spanning several columns uses their full time range.
* **Resolve Subjects** groups repeated labels. Pharos uses active subject codes, names, unique abbreviations and previously confirmed aliases from the same semester. Ambiguous electives, lab alternatives and possible activities ask for a choice. Choose one applicable subject, a custom schedule-only event, or **Ignore**. Clear Lunch and break labels are schedule-only. Confirmed subject aliases are remembered on this device after a successful import.
* **Review Timetable** shows each day’s periods and scanned labels. Filter by unresolved subjects, timing issues or overlaps. Edit an individual period, add a missing one, or remove an incorrect one. Unusual hours are warnings. Invalid times, unresolved entries and overlapping periods require correction before import.
* Review which days will change before saving. Adding keeps existing periods when the schedules do not overlap. Replacing the affected days preserves their recorded attendance in History. Other days remain scheduled.
* Blurry, cropped or borderless images may need header or period corrections. Include the whole header and use a straight, readable screenshot when possible. The importer does not estimate missing clock values or lab durations from the subject text. Inspect short OCR labels such as elective numbers against the original before importing.

The instrumentation suite includes the supplied college timetable PNG and rendered variations. The source image lists **OE-II** on Monday and Saturday.

### Data & Security
*   **Offline-First**: All data is stored locally in a Room database and is fully accessible without an internet connection.
*   **Data Preservation**: Explicit database migration strategy ensures that app updates never result in data loss.
*   **Credential Protection**: Login credentials are encrypted using the Android Keystore and protected by biometric authentication.
*   **Backup & Restore**: Export a JSON backup containing active and archived semesters, timetable associations, schedule-only periods, and attendance history. Version 3 restores the full record graph. Versions 1 and 2 remain importable, but their omitted fields cannot be recovered. Existing active data is archived before a restore replaces the active semester. Exports omit EduPrime login details, and restores preserve the destination's sign-in settings. Android system backup and device transfer exclude the local secure preferences file. Keep exported files private.

### Update System
*   **GitHub Releases**: Uses official GitHub repository (Charan-Guduru/Pharos) as the authoritative update source.
*   **In-Place Updates**: Downloads and installs new versions directly over the existing app, preserving all user data.
*   **User-Friendly Prompts**: Automatic update notifications are limited to once per month to avoid intrusion.

## How Pharos Works

```mermaid
graph TD
    A[EduPrime Portal] -->|Sync| B[Pharos App]
    B --> C{Sync Logic}
    C -->|Foreground/Startup| D[Smart Sync]
    C -->|Periodic| E[Background Worker]
    D & E --> F[Local Room DB]
    F --> G[Dashboard / Stats / History]
    G -->|User Input| H[Attendance Actions]
    H -->|Local Record| F
    F --> I[Verification Engine]
    I -->|Delta Check| J[Notifications]
```

## Technical Architecture

*   **UI Layer**: Jetpack Compose for a modern, reactive Material 3 interface.
*   **ViewModel Layer**: State-driven architecture using Kotlin Coroutines and Flow.
*   **Repository Layer**: Decoupled data handling for network (Retrofit/Jsoup) and local storage (Room).
*   **Verification Engine**: A delta-based comparison system that anchors local claims against portal snapshots to detect mismatches accurately.
*   **Security**: `EncryptedSharedPreferences` and Android Keystore for sensitive metadata.

## Attendance Model

## Verification Engine & Transparency

Expand a record in **History** to see the recorded attendance status, a special situation when present, and any saved remarks. Verification has its own status and explanation. Verification updates preserve the recorded status and remarks, including records available from earlier semesters and Backup v3.

| Verification | Meaning |
| :--- | :--- |
| **Pending** | The portal has yet to reflect the period, or it has yet to be checked. |
| **Verified** | The observed portal changes support the recorded attendance units. |
| **Mismatch** | The observed portal changes conflict with the recorded attendance units. |
| **Unverifiable** | Available totals cannot isolate this period, or it cannot be checked against the active timetable. |
| **Not required** | Holidays and cancelled classes require no attendance verification. |

### Attendance Units
Pharos calculates "Attendance Units" based on timetable duration:
*   **1 Unit** = 1 hour (approx. 60 mins).
*   **Rounding**: Uses `(durationMinutes + 30) / 60` to determine the integer unit count.
*   **Example**: A 3-hour Laboratory entry (10:00 - 13:00) counts as **3 classes**.

## Project Structure

```
app/
├── src/
│   └── main/
│       ├── java/com/vnrvjiet/attendancemonitor/
│       │   ├── data/            # Entities, DAOs, Repositories, API
│       │   ├── ui/              # Screens, Components, Theme, Navigation
│       │   ├── worker/          # WorkManager Sync Workers
│       │   └── util/            # Security, Time, and Navigation Utils
│       ├── res/                 # Layouts, XML Rules, Drawables
│       └── AndroidManifest.xml
├── build.gradle.kts             # Build config and versioning
└── ...
```

## Build & Development

To build a debug APK:
```powershell
./gradlew assembleDebug
```
The APK will be generated at: `app/build/outputs/apk/debug/app-debug.apk`

*   **Application ID**: `com.vnrvjiet.attendancemonitor`
*   **Min SDK**: 26 (Android 8.0)
*   **Target SDK**: 35 (Android 15)

## Version History

### v1.1.0 (planned)

See [the changelog](CHANGELOG.md) for the feature changes and known limitations.

*   **v1.0.8**: Added detailed attendance verification history and resolved `PRESENT` false-verification edge cases.
*   **v1.0.7**: Calendar UI polish, Sunday-first ordering, and refined multi-date UX.
*   **v1.0.6**: Flexible multi-date selection for Leave Forecast.
*   **v1.0.5**: Initial Multi-Day date-range forecast implementation.
*   **v1.0.4**: Overhauled update detection with semantic versioning.
*   **v1.0.3**: Special situation verification (Sports, Events, etc.).
*   **v1.0.2**: Bunk notification fix and whole-day action refinements.
*   **v1.0.1**: Critical verification correctness fix (Snapshot-Anchored Delta).

## Current Status
The source targets v1.1.0 (version code 11). About displays the Gradle version. The application ID is `com.vnrvjiet.attendancemonitor`, Room remains at schema 9, and JSON backups use format v3. The existing APK and metadata in `app/release/` belong to v1.0.10.

The updater reads GitHub release metadata. An explicit version code in parentheses takes precedence. Older releases without that code use numeric tag comparison. Android verifies signing compatibility during installation.

## Local release verification

Build and check both variants with `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease`. Target only an authorized emulator when installing the test APK and running AndroidJUnitRunner. The debug APK is for testing. A distributable upgrade requires the same signing certificate as the published release and an in-place install check.

### Physical-device acceptance

Use a spare authorized device with a valid published v1.0.10 installation and a test EduPrime account. Keep a private backup before testing.

1. Install the signed candidate over v1.0.10 without clearing data. Open About and confirm v1.1.0. Check sign-in, settings, timetable, History, and notifications.
2. Confirm cached attendance opens offline. Cross local midnight offline, open Sync Status, and verify that the old comparison is cleared. Reconnect and run manual sync. Check that startup and background synchronization respect freshness, recover from failures, and use the normal hourly schedule.
3. Use a test semester transition to review and archive prior data. Rename an active subject, correct an obsolete period link, and verify the old attendance in History. Delete a period with attendance and test Copy Mon on a day with existing records.
4. Scan the reference timetable and verify six days, seven clock columns, 32 entries, and six Lunch periods at 01:00–01:40 PM. Review an ambiguous subject, save an abbreviation, and confirm its reuse within the same semester. Check that JSON flags obsolete codes.
5. Forecast a whole day and a single lab. Mark a day absent or holiday, check protected records, then verify that History keeps the reason and remarks separate from verification.
6. Export and restore a backup on a test installation. Check archived and current records, inspect the export for omitted login details, and sign in again if needed.
7. Exercise the updater against an approved test release. Test an interrupted download, cancel the installer once, then install the compatible candidate in place.

---
*Pharos is maintained as a living project. Documentation is updated with every implementation task.*
