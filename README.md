# Rating List

An offline-first Android application for maintaining customizable personal collections of films, series, anime, games, or any other items.

Developer: **kimshik**  
Application ID: `com.kimshik.ratinglist`  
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

Navigation and initial collection creation (increment 04). Home reads the Room database. Create a collection with a staged template, define field types and rating scales, and select an optional secondary preview field. Confirm saves the collection and opens its browser; Cancel preserves the database. Collections can be archived, restored or permanently deleted after confirmation. Existing template editing, card creation, search, sorting and profile backup remain pending. No demonstration data is inserted.

## Project documentation

- [Functional specifications](SPECIFICATIONS.md)
- [Architecture](ARCHITECTURE.md)
- [Database plan](DATABASE.md)
- [Design system](DESIGN.md)
- [Roadmap](ROADMAP.md)
- [Changelog](CHANGELOG.md)

Source code and personal data are independent. The Git repository stores source code; the future profile import/export feature will transfer personal data between phones.
