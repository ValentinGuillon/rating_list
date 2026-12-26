# Rating List

An offline-first Android application for maintaining customizable personal collections of films, series, anime, games, or any other items.

Developer: **valenting**  
Application ID: `com.valenting.ratinglist`  
Minimum Android version: Android 8.0 (API 26)

## Build and run

Open this directory in Android Studio, allow Gradle sync to finish, and run the `app` configuration on a connected Android device or emulator. Keep `local.properties`, SDK files, generated build outputs, personal backups and signing keys out of Git.

From the project directory, with the Android SDK and Gradle JDK configured:

```sh
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

The Gradle wrapper and version catalog are checked in. Do not independently upgrade build dependencies while establishing the first working milestones.

## Current milestone

Redesign 3 — interchangeable Primary fields and optional card content. Any of the seven current field types can be Primary, including multi-entry Date and Period. Changing the designation preserves every stored value and stable ID. Room schema 8 stores all card content in typed value rows; portable profile v6 imports versions 1–5. Android build and device validation are required before merging this increment. Home lists collections by original creation order; the explicit Room 1-to-2 migration retains existing data and backfills order using the original SQLite row IDs. Create and edit templates, archive and restore collections and fields, create cards using all seven current field types, open card previews, edit saved cards and confirm permanent deletion. Card editors stage all changes until confirmation; archived values remain preserved. Card View uses vertically centred rounded field panels when space permits. Date and Period accept zero or multiple entries with optional month and day; older year and plural types migrate without losing precision; new date-related fields start empty, and rating scales are read-only while used by any card. Search, typed reversible sorting, Random and collection navigation state are implemented. Home → ⋮ → Import / Export supports portable JSON backups and validated full-profile replacement. Export your profile before changing phones or uninstalling the app. Scrollable screens use conditional fading edges. No demonstration data is inserted. See [Pre-release review](PRE_RELEASE_REVIEW.md) for verified checks, limitations and the signing checklist.

## Project documentation

- [Functional specifications](SPECIFICATIONS.md)
- [Architecture](ARCHITECTURE.md)
- [Database plan](DATABASE.md)
- [Design system](DESIGN.md)
- [Roadmap](ROADMAP.md)
- [Changelog](CHANGELOG.md)

Source code and personal data are independent. The Git repository stores source code; the profile import/export feature transfers personal data between phones.

Backups contain personal data in plain-text JSON; save them in a private location and keep them outside the source repository. The import dialog offers to export the current profile first; import replaces rather than merges collections.
