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
| Package | `com.valenting.ratinglist` |

The initial project built and ran on the user's phone. Keep its known-working build configuration unchanged until a milestone specifically requires additional dependencies. The versions above describe the supplied files, not a recommendation to upgrade.

## Architecture direction

One application module initially. Use Kotlin and Jetpack Compose, Material 3, a local Room database, ViewModels and StateFlow, Navigation Compose, DataStore for global preferences, and Android’s built-in JSON API for versioned profile backups. Preferences DataStore 1.1.7 is now installed (conservative stable release); Room 2.8.5 and KSP 2.3.16 are added in increment 03; Navigation Compose 2.9.7 is added in increment 04; full ViewModel integration remains planned. Profile backup uses the platform JSON API instead of a new serialization dependency.

```text
com.valenting.ratinglist/
  MainActivity.kt                  Activity, preference collection and root theme/language
  ui/
    theme/                        Semantic colour palette, Material theme and typography
    components/                   Shared UI primitives
    development/                  Temporary diagnostic screen
    navigation/                   Navigation graph and stable route IDs
    screens/home/                 Home shell, collection tile projection and menu
    screens/template/             Shared staged creation and editing; choice option editor
    screens/collection/           Collection browser, rename dialog and archived collections
    screens/card/                 Staged card editor, full card view and value selectors
    screens/backup/               Import/export document pickers and confirmation flow
    localization/                 Localized Compose resource provider
  domain/                         Field types, typed values, normalization and typed sorting/search
  data/                           Planned repositories
    local/                        Room entities, DAO, repository and database
    preferences/                  DataStore and preference model
    backup/                       Portable profile codec and validation
```

Implemented directories coexist with planned directories listed for orientation. Future directories are a proposed organization, subject to adjustment as features are implemented. Keep one-way data flow: immutable UI state down, user actions up, repository operations executed via ViewModel/application logic. Room is the source of truth for collection data; edit drafts are separate from persisted data. Template changes and destructive operations must be atomic, with validation at the persistence boundary as well as in UI. Avoid adding unnecessary dependency injection or extra Gradle modules at this early stage.

## Milestone checks

Build and run each increment on the actual device before committing it. Add unit tests for pure validation, sorting and backup logic; add database and UI tests when corresponding functionality exists. Prefer resource-based UI strings for localization and use semantic theme tokens rather than inline hex colors in screens. Use stable IDs for navigation and storage rather than names. Preserve application ID and signing credentials across releases. Do not store user data or signing credentials in the repository.

## Preference and localization implementation

`PreferencesRepository` owns global `dark_theme` and `language` preferences, using one application-context DataStore file named `rating_list_settings`. First launch defaults to English and follows the system theme until the first manual toggle; the two choices thereafter persist independently. `RatingListLanguage` provides a localized Android resource context to Compose via `LocalResources`; changing the language does not recreate the Activity or translate user-entered values. All future Compose labels and plurals must be defined in both `values` and `values-fr`. Future non-Compose UI and locale-sensitive formatting must explicitly respect the selected language. DataStore has transactional toggles, visible write-failure feedback and retries on I/O read failures. Home receives collections and callbacks as parameters. Since increment 03, it reads observable Room collection summaries; no fake data is inserted. Creation and navigation are implemented in increment 04.

## Database implementation (03)

`RatingListDatabase` is a process-wide singleton built with application context. `CollectionRepository` owns transactions and validation; `CollectionDao` defines storage queries. Home observes the summary query and shows loading or a localized read failure instead of treating a failed load as an empty database. Future screen ViewModels will call repository methods. The user confirmed the original Room instrumentation tests passed on the phone.

## Navigation and staged creation (04)

Navigation Compose 2.9.7 uses stable UUID arguments for collection destinations. The Home entry remains on the stack; confirmed creation and restoration remove the creation/archive route before opening the collection. Home summaries stay reactive. A collection currently loads a transactionally consistent snapshot on entry; reactive card browsing will be implemented with card editing. The initial creation draft is an immutable Kotlin model separate from Room, with stable temporary field IDs, a saveable encoding and validation. Compose owns the draft and invokes a suspend repository action only on explicit confirmation. No partial template is written on Cancel. Full ViewModel integration remains future work. Increment 11 reuses the creation editor for existing templates; a frozen snapshot and the pure TemplateEditRules resolver describe the proposed operations. Only Confirm calls the atomic repository update. Existing field and option identities are preserved, and navigation refreshes the collection snapshot after confirmation. Field archives and removal decisions are staged in the shared draft, including across saved-instance-state restoration. Choice option order and secondary preview selection are persisted atomically with initial creation; no schema migration is necessary. Reorder buttons keep the moved row anchored at its previous viewport offset, subject to scroll bounds, via a same-remeasure lazy-list scroll request. Both draft validation and repository writes keep the current Primary at position zero. Redesign 3 makes the designation interchangeable across all selectable types, preserves other fields’ relative order and restores archived fields by ID without introducing a second Primary. Current saved templates and profiles require the Primary to be first.

## Card management and creation order (15)

The card editor keeps saveable raw input strings keyed by stable field ID; `CardValueDraft` parses and validates them into typed `FieldValue` objects. `CardSnapshot` adapts stored values to the editor and card displays. Confirm writes only changed active fields through the repository; archived values are not included. Card creation replaces the creation route with Card View, and existing card edits pop back to Card View. The navigation refresh token reloads collection and card snapshots after writes. Collection creation order is stored explicitly and preserved by current-profile import/export.

## Profile backup (19)

`ProfileBackupHost` registers Activity Result document pickers at the root, using Android’s Storage Access Framework; no broad storage permission or server is required. `ProfileBackupCodec` encodes a UTF-8 JSON format independent of Room schema versions. `ProfileBackupValidation` checks the complete snapshot, stable unique IDs, normalized names (duplicate names permitted), relationships, archive flags, typed values, scales, and preview/sort references. The repository exports a consistent database snapshot under a read transaction. Import reads and validates off the main thread, shows the incoming counts and allows exporting the current profile first. A confirmed replacement deletes and reinserts rows in a single Room transaction; any database failure rolls back the full replacement. Language, theme and time format are optional to restore and use a separate atomic DataStore edit after the Room commit. A settings-write failure is reported separately. An interrupted or dismissed pre-confirmation import never replaces data. Backup files are private user data, not Git artifacts. The format supports files up to 32 MiB. Redesign 2 introduced non-unique name indexes and profile v5. Redesign 3 introduced uniform typed value storage. Redesign 5 removed historical compatibility. Redesign 6 introduced Room schema 10 and profile v8; Redesign 7 retains schema 10 and advances profile v9, then v10 for fractions. Redesign 8 kept schema 10 and advanced to profile v12 (v11 preceded arbitrary years). Redesign 9 uses semantic schema guard 11 and profile v13; physical tables are unchanged. Redesign 10 retains schema 11 and advances the current-only profile to v14. Historical versions are unsupported. No dependencies change. Explicit archive selection uses stable IDs, never name-based identity inference.

## Interchangeable Primary (Redesign 3)

`CardEntity` contains only stable card and collection IDs. All typed content is stored in `FieldValueEntity`, including the Primary. `TemplateCreationDraft` and `TemplateEditRules` stage role changes separately from data; the repository updates roles and references atomically without converting or moving value rows. `CardSnapshot` projects typed Primary values for duplicate comparison, default tie-breaking and search. UI formatting uses the selected language and remains separate from identity and equality. Current-profile backup and restore preserve all values, including archives.

Redesign 4 adds a pure `TemplateEditRules.changes` projection comparing the frozen original template with the resolved valid draft. It describes net changes by stable field and choice-option identity, including affected-card counts from the original snapshot. `TemplateEditRules.comparison` derives both complete active field lists and otherwise-hidden permanent deletions of previously archived fields from that same resolved state and net-change projection. `TemplateChangeSummary` localizes and renders comparison rows paired by stable field ID, with absent counterparts left blank. Both columns retain their actual field order. Deliberate moves have separate old/new rows with blank counterparts; a longest order-preserving sequence of the remaining IDs aligns as many unchanged fields as possible. Ambiguous moves may require neutral split rows rather than guessed move attribution. Each split row has a distinct lazy-list key. Archive and restore transitions appear only in the active comparison; permanently deleted previously archived fields appear once in a full-width destructive section above it, separated by a divider; they never enter the aligned active rows. The shared duplicate collection rows and explicit destructive consequences are part of the same scroll list. A semantically unchanged draft closes without a write. The repository's staged transaction and stale-snapshot checks are unchanged.


## Choice (Redesign 5)

Choice replaces Rating and Status. `ChoiceScaleEdit` stages option identity, label, order and explicit removal decisions. A used option may be renamed or reordered without changing saved selections. The repository applies edits atomically, parks conflicting label keys during swaps, clears only removed option IDs, and deletes cards with no remaining active or archived values. `TemplateEditRules.cardsEmptiedByDeletion` predicts these consequences for the final summary; the actual database result must match. Sorting and filters use option IDs, not user labels, and valid filters survive template edits. All current selectable types can still serve as Primary or Secondary. The development schema is current-only; reset the debug app explicitly for incompatible development schemas, never silently or on the release app.

## Tags (Redesign 6)

`TagValues` encodes ordered single-line labels in the existing typed text payload and normalizes identity within one field without folding case. `CollectionSnapshot.tagVocabulary` derives suggestions from saved values; there is no tag dictionary table to synchronize or create during a draft. `CollectionRepository` preserves typed capitalization and validates filter membership at the transaction boundary, then prunes unused exact filter keys on deletions/edits. `TagFieldEditor` and `TagEntryDialog` stage card-local changes; discovery is case/accent-insensitive, while selecting a suggestion copies its exact label. `CardBrowsing` sorts by the first saved tag in Default alphabetical order and supports Any (OR) and All (AND) filters on exact tag keys; both modes use the existing token column. The profile validator checks canonical nonempty lists, case-sensitive uniqueness and valid filter membership. Schema 10 adds `sortTagKeys`; no migration or destructive fallback is registered.

## Ordered multi-entry values (Redesign 7)

`NumberValues` validates and encodes exact ordered decimal/fraction lists in the existing numeric payload; `PartialDate` and `PartialPeriod` preserve order and repeated members instead of sorting or deduplicating. `MultipleEntryDraft` keeps positional empty rows separate from persisted values, and `CardValueDraft` parses only nonempty rows while rejecting invalid members. `MultipleEntryEditor` supplies common add-below, reorder and removal controls; the Card Editor opens the staged selector at the inserted index for Date(s) and Period(s), leaving Number(s) input behavior unchanged; Date(s) uses a compact entry button and reusable, staged component dialog with visible boundary-clearing controls and automatic finer-component picker progression; the current Period(s) picker commits a period only once both endpoints are valid. Numeric rows have independent focus-region keys. Card View and compact previews format lists without losing order. The `ExactNumber` representation retains unreduced integer fractions while a reduced rational key supplies exact numeric comparison. Numerically tied fractions sort by descending unreduced denominator in ascending order, before decimals; reversing the sort reverses that order. Primary duplicate comparison instead uses canonical representation tokens, preserving multiplicity but ignoring list order. Repository validation and the current profile preserve typed payloads; the multi-entry redesign retained the existing physical tables. Numerical sorting uses the first member for now. `PartialDate` stores a contiguous six-component span; `DateDisplay` formats explicitly stored components only, and `CardBrowsing` preserves group order across direction changes. The independent DataStore `use24HourClock` flag reaches formatting, search and selectors via a composition local; backup preference restoration includes it. `CalendarYear` supplies arbitrary-precision astronomical years, positive BC/AD input magnitudes, and Gregorian leap-year rules without narrowing to Java calendar types. The Date year dialog keeps an inline era toggle beside the direct input and a finite scrolling window; both selection paths apply the same validation and finer-component advancement. The shared component picker retains saved selection; `datePickerStartValue` returns the current or nearest legal year for a missing Year and null for other missing components. A null selection starts the choice list at its top with Confirm disabled, distinct from Choice's actual empty-string absence option. The year list has no decade jumps. `DateDisplay` separates calendar and time with a comma; `PeriodDisplay` retains the endpoint dash. `PartialPeriod` now uses the extended endpoint model described below; advanced sort strategies are deferred.


## Extended periods and duration ranges (Redesign 9)

`PartialPeriod` contains a `PartialDate` Start and an explicit `PeriodEnd.Fixed` or `PeriodEnd.Present`. `PeriodEntryDraft` keeps incomplete or incompatible endpoints separate from validated stored values; neither changing Start nor switching endpoint selectors rewrites End. `PeriodEntryDialog` reuses `DateComponentRows` and `DateComponentDialog`. `nextEmptyDateComponent` now stops at an already-populated next finer component in both date and period editors. An empty End may begin only with Start's coarsest component; a mismatched End is repaired through adjacent additions or explicit boundary clears. Cross-endpoint chronology is validated at overview confirmation, rather than blocking intermediate picker choices that may be needed for repair.

`PeriodDuration` calculates minimum legal finer components without persisting them. Gregorian day indices use exact BigInteger 400-year cycles with floor-based arithmetic for negative years. Year-bearing periods use whole clamped calendar years/months followed by elapsed days/time; yearless month-only periods display calendar months, while yearless day/time periods use elapsed units and possible min/max bounds. Three adjacent-year leap/common shapes and twelve month shapes cover the complete Gregorian cycle, excluding impossible inferred endpoints. The exact elapsed-second bounds are available separately from display units for future advanced sorting. Present is resolved against one injected local clock snapshot on view/refresh; a future Start can make its duration unavailable without corrupting saved identity. The current browse criterion remains earliest Start, with Date(s) precision groups. `PeriodDisplay` localizes endpoint and duration text; only Card View adds duration lines, while preview/search/archive displays use endpoints. No clock-dependent writes or background work are required.

## Standalone durations (Redesign 10)

`StandaloneDuration` models independent nullable BigInteger quantities; at least one component must be supplied. The canonical six-slot encoder/decoder retains explicit zeros and representation, validates bounds, and rejects malformed persisted lists. `FieldValue.Durations`, `CardValueDraft`, `CardSnapshot`, the repository and profile validator integrate this type using the existing text payload. Duplicate identity compares canonical encoded multisets, not magnitude. `CardBrowsing` compares exact average Gregorian seconds for the first duration (31,556,952 seconds/year, 2,629,746 seconds/month, and fixed smaller units); normal Primary ties and missing-last behavior remain. The same average convention is used for voluntary standalone normalization, not anchored period arithmetic.

`DurationEntryDialog` stages six independently editable integer inputs in a saveable draft. Normalize decomposes the exact comparison-second magnitude by the same six unit multipliers, largest first, retaining the entire remainder down to seconds. It can cross the day/month boundary without rounding under the average Gregorian convention; it removes explicit zero components only on request and retains zero seconds for an all-zero duration. A digit-limit overflow disables Normalize without losing the draft. The shared multiple-entry editor immediately opens added Duration entries and retains positional identity. Shared localized plural resources format all explicitly supplied standalone units for card display and search, while Period(s) still omits zero units and computes its own calendar-dependent durations. No Room schema, dependency or existing stored-value changes are required.
