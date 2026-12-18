# Architecture

## Current build baseline (from the generated project)

| Item | Version / value |
|---|---|
| Android Gradle Plugin | 9.5.3 |
| Gradle wrapper | 9.6.0 |
| Kotlin Compose plugin | 2.2.10 |
| Compose BOM | 2026.02.01 |
| Compile / target SDK | 37 |
| Minimum SDK | 26 |
| Java source/target compatibility | 11 |
| Gradle daemon toolchain | 25 |
| Package | `com.kimshik.ratinglist` |

The initial project built and ran on the user's phone. Keep its known-working build configuration unchanged until a milestone specifically requires additional dependencies. The versions above describe the supplied files, not a recommendation to upgrade.

## Architecture direction

One application module initially. Use Kotlin and Jetpack Compose, Material 3, a local Room database, ViewModels and StateFlow, Navigation Compose, DataStore for global preferences, and Kotlin Serialization for versioned profile backups. The latter libraries are planned, not installed yet. Add them in compatible versions at the milestone where they are needed.

```text
com.kimshik.ratinglist/
  MainActivity.kt                  Activity and temporary preview entry point
  ui/
    theme/                        Semantic colour palette, Material theme and typography
    components/                   Shared UI primitives
    development/                  Temporary diagnostic screen
    navigation/                   Planned navigation graph and route IDs
    screens/                      Planned feature screens and screen state
  domain/                         Planned models, validation and sorting logic
  data/                           Planned repositories
    local/                        Planned Room entities, DAOs and migrations
    preferences/                  Planned DataStore
    backup/                       Planned backup codec and validation
```

Only existing implementation directories are created at this stage. Future directories are a proposed organization, subject to adjustment as features are implemented. Keep one-way data flow: immutable UI state down, user actions up, repository operations executed via ViewModel/application logic. Room is the source of truth for collection data; edit drafts are separate from persisted data. Template changes and destructive operations must be atomic, with validation at the persistence boundary as well as in UI. Avoid adding unnecessary dependency injection or extra Gradle modules at this early stage.

## Milestone checks

Build and run each increment on the actual device before committing it. Add unit tests for pure validation, sorting and backup logic; add database and UI tests when corresponding functionality exists. Prefer resource-based UI strings for localization and use semantic theme tokens rather than inline hex colors in screens. Use stable IDs for navigation and storage rather than names. Preserve application ID and signing credentials across releases. Do not store user data or signing credentials in the repository.
