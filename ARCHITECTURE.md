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

One application module initially. Use Kotlin and Jetpack Compose, Material 3, a local Room database, ViewModels and StateFlow, Navigation Compose, DataStore for global preferences, and Kotlin Serialization for versioned profile backups. Preferences DataStore 1.1.7 is now installed (conservative stable release); Room 2.8.5 and KSP 2.3.16 are added in increment 03; Navigation Compose 2.9.7 is added in increment 04; full ViewModel integration and Kotlin Serialization remain planned. Add them in compatible versions at the milestone where they are needed.

```text
com.kimshik.ratinglist/
  MainActivity.kt                  Activity, preference collection and root theme/language
  ui/
    theme/                        Semantic colour palette, Material theme and typography
    components/                   Shared UI primitives
    development/                  Temporary diagnostic screen
    navigation/                   Navigation graph and stable route IDs
    screens/home/                 Home shell, collection tile projection and menu
    screens/template/             Staged new-collection template editor
    screens/collection/           Collection browser and archived collections
    localization/                 Localized Compose resource provider
  domain/                         Field types, typed values, normalization; sorting planned
  data/                           Planned repositories
    local/                        Room entities, DAO, repository and database
    preferences/                  DataStore and preference model
    backup/                       Planned backup codec and validation
```

Implemented directories coexist with planned directories listed for orientation. Future directories are a proposed organization, subject to adjustment as features are implemented. Keep one-way data flow: immutable UI state down, user actions up, repository operations executed via ViewModel/application logic. Room is the source of truth for collection data; edit drafts are separate from persisted data. Template changes and destructive operations must be atomic, with validation at the persistence boundary as well as in UI. Avoid adding unnecessary dependency injection or extra Gradle modules at this early stage.

## Milestone checks

Build and run each increment on the actual device before committing it. Add unit tests for pure validation, sorting and backup logic; add database and UI tests when corresponding functionality exists. Prefer resource-based UI strings for localization and use semantic theme tokens rather than inline hex colors in screens. Use stable IDs for navigation and storage rather than names. Preserve application ID and signing credentials across releases. Do not store user data or signing credentials in the repository.

## Preference and localization implementation

`PreferencesRepository` owns global `dark_theme` and `language` preferences, using one application-context DataStore file named `rating_list_settings`. First launch defaults to English and follows the system theme until the first manual toggle; the two choices thereafter persist independently. `RatingListLanguage` provides a localized Android resource context to Compose via `LocalResources`; changing the language does not recreate the Activity or translate user-entered values. All future Compose labels and plurals must be defined in both `values` and `values-fr`. Future non-Compose UI and locale-sensitive formatting must explicitly respect the selected language. DataStore has transactional toggles, visible write-failure feedback and retries on I/O read failures. Home receives collections and callbacks as parameters. Since increment 03, it reads observable Room collection summaries; no fake data is inserted. Creation and navigation are implemented in increment 04.

## Database implementation (03)

`RatingListDatabase` is a process-wide singleton built with application context. `CollectionRepository` owns transactions and validation; `CollectionDao` defines storage queries. Home observes the summary query and shows loading or a localized read failure instead of treating a failed load as an empty database. Future screen ViewModels will call repository methods. The user confirmed the original Room instrumentation tests passed on the phone.

## Navigation and staged creation (04)

Navigation Compose 2.9.7 uses stable UUID arguments for collection destinations. The Home entry remains on the stack; confirmed creation and restoration remove the creation/archive route before opening the collection. Home summaries stay reactive. A collection currently loads a transactionally consistent snapshot on entry; reactive card browsing will be implemented with card editing. The initial creation draft is an immutable Kotlin model separate from Room, with stable temporary field IDs, a saveable encoding and validation. Compose owns the draft and invokes a suspend repository action only on explicit confirmation. No partial template is written on Cancel. Existing field editing and full ViewModels remain future work. Rating option order and secondary preview selection are persisted atomically with initial creation; no schema migration is necessary. Reorder buttons keep the moved row anchored at its previous viewport offset, subject to scroll bounds, via a same-remeasure lazy-list scroll request. Both draft validation and repository creation lock the primary field at position zero. Previously saved templates are not rewritten; restoring older in-progress drafts moves their primary field to the top without changing other fields' relative order.
