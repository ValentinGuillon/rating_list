# Rating List

An offline-first Android application for maintaining customizable personal collections of films, series, anime, games or anything else you want to organize.

**[Download Rating List (Releases)](https://github.com/ValentinGuillon/rating_list/releases)**

Updates are manual. From Home, choose Update in the overflow menu to open the latest GitHub release page. If a newer version is available, download the Rating List APK under Assets and install it over the existing app without uninstalling.

Rating List is an original idea and concept by Valentin Guillon, developed entirely with the assistance of artificial intelligence (ChatGPT).

Developer: **valenting**  
Application ID: `com.valenting.ratinglist`  
Minimum Android version: Android 8.0 (API 26)

## Features

- Create collections with customizable templates, Primary and Secondary preview fields, and nine field categories: Text, Notepad, Numbers, Dates, Periods, Durations, Choice, Tags and Images.
- Save repeated values in their chosen order, exact numbers and fractions, flexible dates, calendar periods and durations. Archive collections or fields without losing their values.
- Browse with type-specific sorting, quick and advanced search, Random and card-to-card navigation. Edit cards or individual fields and set reminders for dates.
- Store original images, including animated GIFs and WebP, with an image gallery and original-file download.
- Use English or French, Light or Dark appearance and an independent 12/24-hour clock setting.
- Work offline, save and restore complete portable profiles as JSON or ZIP, and optionally connect Google Drive to recover a profile on a new device and synchronize multiple devices.

Google Drive access is limited to the application's private data folder. Shared content uses your Google storage quota; unused original images are automatically removed when safe. Drive is optional. Local export and import remain independent of it. To transfer or recover your library, use a portable export or Rating List's Drive connection rather than Android's system app-data backup. Contact: ratinglist.app@gmail.com. [Privacy policy](https://valentinguillon.github.io/rating_list/privacy.html) (also available from the Home menu).

## Build and run

Open this directory in Android Studio with the Android SDK and Gradle JDK configured. Use the checked-in wrapper and version catalog. Debug installs use `com.valenting.ratinglist.debug`, separate from release.

```sh
./gradlew assembleDebug
./gradlew testDebugUnitTest
./gradlew lintDebug
```

Keep SDK paths, personal backups, signing credentials and generated build output outside Git. See [Drive setup](GOOGLE_DRIVE_SETUP.md) for OAuth registration. A publicly distributed APK requires its own valid release signing configuration and matching Google registration.

## Project documentation

- [Functional specifications](SPECIFICATIONS.md) — current product behavior
- [Design system](DESIGN.md) — theme and interaction rules
- [Architecture](ARCHITECTURE.md) — implementation boundaries
- [Database and portable format](DATABASE.md) — initial public formats and invariants
- [Synchronization design](SYNC_DESIGN.md) — shared-profile safety and maintenance
- [Testing](TESTING.md) and [Advanced search lab](ADVANCED_SEARCH_TESTING.md) — synthetic fixtures and regression procedures
- [Release checklist](ROADMAP.md) and [Changelog](CHANGELOG.md)

Generate the three synthetic test profiles with `python3 tools/generate_test_profile.py`. They are under `app/src/androidTest/assets/` and are not shipped in the app. Use disposable profiles for tests, not a valuable personal library.
