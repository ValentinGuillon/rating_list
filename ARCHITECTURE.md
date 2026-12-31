# Architecture

Rating List is a single native Android application module using Kotlin, Jetpack Compose Material 3, Room, DataStore and WorkManager. The checked-in `gradle/libs.versions.toml` and `app/build.gradle.kts` define the toolchain. Minimum SDK is 26; compile and target SDK are 37. The debug package suffix isolates development installs. The first public database and portable profile formats are version 1. No development data migration or destructive fallback is supplied.

## Boundaries

| Area | Responsibility |
|---|---|
| `domain/` | Typed value codecs, validation, exact comparisons, partial civil dates, periods, duration arithmetic, reminder scheduling, browsing, template and draft rules. No network or UI dependency. |
| `data/local/` | Room entities and DAOs, coherent repository transactions, snapshots and profile identity. |
| `data/backup/` | Canonical portable content, metadata/fingerprints, bounded JSON/ZIP validation and original-byte export. |
| `data/images/` | Immutable SHA-256 originals, draft staging, checked installation, decoding, downloading and reference collection. |
| `data/preferences/` | One DataStore, local language/theme/clock and startup acknowledgement state. |
| `data/reminders/` | Android permission-aware scheduling and grouped notification delivery, using per-occurrence identities and device-local activation. |
| `data/sync/` | Causal content, journal, deterministic merge, explicit conflict review, verified current-generation exchange, immutable authority and maintenance. |
| `data/cloud/` | Google authorization, bounded appData REST operations, device-local connection/witness storage, serialized runtime and durable WorkManager triggers. |
| `ui/` | Compose screens, staged editing, reusable themed components and local navigation state. |

## Mutation and presentation

`CollectionRepository` is the domain mutation boundary. A genuine committed content change advances the profile state and enrolled causal journal in the same SQL transaction. No-op edits and local browsing/preferences do not create shared changes. Images are staged and verified outside the SQL mutation, then installed under the image-store coordination lock. Foreign keys, complete validated snapshots, exact source identities and current state checks prevent partial writes and stale confirmations. Do not write directly to Room from network or UI paths.

`MainActivity` and `RatingListNavigation` own startup gates and navigation. Compose state holds drafts until confirmation; the repository and `SyncEditorGate` protect against remote application while a draft is open. Successful persistence and navigation are separate, so navigation failure cannot repeat a committed mutation. Normal browsing uses live snapshots while detailed swipe sessions retain their original ordered IDs and skip deleted cards. Remote deletion of an open collection returns to Home. The theme is semantic and shared, without dynamic system palettes. EN/FR resource names must match; user-entered values are not translated.

## Storage and recovery

The Room file is `rating_list.db`. Original bytes live under `filesDir/rating-list-images`; draft and transfer work use temporary directories. Images are immutable and deduplicated by content hash, never recompressed on export or synchronization. Local garbage collection protects active, archived, draft, pending and retained synchronization references. Read the [database description](DATABASE.md) for the exact schema and profile rules.

Android's system app-data backup is disabled, with explicit exclusions for cloud backup and Android device transfer. A database copied without the `noBackupFilesDir` link and synchronization witnesses could represent an invalid replica. Users recover content through the checked portable format or the optional Drive connection. The app does not depend on Android automatic backup.

`CloudRuntime` owns authorization and link/session serialization. WorkManager schedules current-identity-bound work, not copies of mutable user content. The Drive adapter requests only `drive.appdata`; no stored access tokens, private keys or separate application server are required. Shared state and local state are distinct. A verified remote observation is not an applied local state. See [Synchronization design](SYNC_DESIGN.md) for the safety boundaries.

## Development and changes

Preserve the active product specification and test its affected invariants. Use isolated synthetic test data; fake Drive tests cannot prove actual provider behavior, and host tests cannot prove Room or Compose behavior. Run the complete regression before public release. Future public format changes require explicit compatibility and migration tests; old development implementations are not part of that contract.
