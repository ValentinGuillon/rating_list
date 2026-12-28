# Roadmap

## Current redesign sequence

Redesigns 1 (UI foundations), 2 (duplicate names, archives and browsing) and 3 (interchangeable typed Primary and empty values) are merged. Redesign 4 (template comparison, nonempty cards and reusable synthetic test profile) is merged. Redesign 5 (editable Choice replacing Rating and Status) is merged. Redesign 6 (ordered Tags, autocomplete and Any/All filters) is merged. Redesign 7 (unified multiple-entry controls, Number(s) and exact fractions) is merged. Redesign 8 (Date(s), arbitrary years and time preferences) is approved and merged (PR #9). Redesign 9 (Period(s), Present and duration ranges) is approved and merged (PR #10). Redesign 10 (Duration(s), normalization and directional scroll indicators) is approved and merged (PR #11, `10cf3ae`). Redesign 11 (Added, compact type-specific sorting options, multi-field typed searching, multiple Choice selection, five period relationships and muted empty-value cards excluded from Random) is approved and merged (PR #12, `15e2055`). Redesign 12 (field-type conversions) was cancelled by the user before implementation: existing field types stay locked, and manual creation/transfer/archive is preferred. Redesign 13 implements adaptive card previews with complete multiline values and Period durations; Android validation and user approval are pending. Redesign 14 will address additional refinements and possible features, with scope to be agreed separately before implementation. Maintain the manual test profile throughout future redesigns. The roadmap can evolve; the app is treated as unreleased during development, so historical database/backup compatibility is no longer mandatory. Potential future feature (not assigned a redesign number): optional per-date alerts/reminders, including possible recurrence for incomplete dates. Scheduling, precision, stable entry identity, permissions and lifecycle semantics require later design. The historical increments below document earlier development, not new requirements.

| Phase | Objective | Status |
|---:|---|---|
| 0 | Android Studio, initial app build, phone test, GitHub repository | Completed by user |
| 1 | Architecture and specification documentation | Added; review as needed |
| 2 | Colour themes and reusable UI foundations | Completed; user confirmed on-device Light/Dark preview |
| 3 | EN/FR localization and persistent theme/language preferences | Completed; user confirmed on-device testing |
| 4 | Database architecture and Room implementation | Completed; user confirmed all three original Room tests passed on phone |
| 5 | Navigation architecture | Initial graph and directional animations tested by user; existing-template navigation added |
| 6 | Home and collection management | Creation, opening, archiving, restoration, rename and deletion implemented; creation-order migration added (device validation pending) |
| 7 | Template creation/editing | Creation and refinements validated by user; existing template modification and stable rating-scale editing implemented, testing pending |
| 8 | Card creation/viewing/editing | Implemented in increment 15; device validation pending |
| 9 | Field types and selection dialogs | All eight selectable types implemented and approved through Redesign 10 |
| 10 | Search, sorting, random | Redesign 11 approved and merged |
| 11 | Archive/recovery | Collection archive/recovery tested by user; field archive/recovery/deletion now staged in editor, testing pending |
| 12 | Validation and unsaved change protection | Template validation tested; card validation and discard implemented, device validation pending |
| 13 | Versioned profile import/export | Implemented in increment 19; device validation pending |
| 14 | Testing and bug fixes | Pre-release source review and standalone tests complete; full Android test suite and release build pending |
| 15 | Signed APK generation | Planned |
| 16 | Convert and import existing TXT lists | Planned |

Increment 15 adds card creation, viewing, editing, permanent deletion and all field selectors, with original creation order for collections (Room schema 2). Increment 16 adds shaped/centred Card View panels, Month Year, current-year defaults for new Year Period values, rating deletion protection and clearer field removal feedback. Increment 17 adds live search, typed sorting, Random, collection navigation state, full rating-scale locking and Card View color/month-label refinements. Increment 18 adds immediate sorting, persistent Status filters (schema 3), hidden missing sort values, expandable search, red deletion buttons and field-label refinements. Increment 19 adds versioned profile import/export and moves Secondary preview to the top of the template editor. Increment 20 unifies Year, Month Year and Years into Date/Dates, adds optional day precision, preserves old data through Room schema 4 and imports version-1 and version-2 backups. Home now displays Rating List. Increment 21 unifies Year Period into Period, adds Periods with flexible endpoint precision, newline-separated lists in Card View, Room schema 5 and backup version 3 (versions 1 and 2 remain importable). Increment 22 merges singular/plural Date and Period fields, starts new periods empty, and preserves all values with Room schema 6 and backup v4. User confirmed profile backup works on device. Next: final device testing, then signing and legacy list conversion. Final visual matching against the latest Figma edits remains pending. Device tests include `CollectionOrderMigrationTest` and `CollectionRepositoryTest`.

Increment 23 adds shared directional scroll hints for screens, archives, editors, selectors and the profile replacement dialog. Device validation pending.

Increment 24 replaces the directional chevrons with conditional fading edges, including selector dialogs; device validation pending.

Increment 25: pre-release review of the complete committed project, search normalization optimization and Git signing-file safeguards. See `PRE_RELEASE_REVIEW.md`. No schema or dependency changes.
