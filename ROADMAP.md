# Roadmap

## Current redesign sequence

Redesigns 1 (UI foundations), 2 (duplicate names, archives and browsing) and 3 (interchangeable typed Primary and empty values) are merged. Redesign 4 (template comparison, nonempty cards and reusable synthetic test profile) is merged. Redesign 5 (editable Choice replacing Rating and Status) is merged. Redesign 6 (ordered Tags, autocomplete and Any/All filters) is merged. Redesign 7 (unified multiple-entry controls, Number(s) and exact fractions) is merged. Redesign 8 (Date(s), arbitrary years and time preferences) is approved and merged (PR #9). Redesign 9 (Period(s), Present and duration ranges) is approved and merged (PR #10). Redesign 10 (Duration(s), normalization and directional scroll indicators) is approved and merged (PR #11, `10cf3ae`). Redesign 11 (Added, compact type-specific sorting options, multi-field typed searching, multiple Choice selection, five period relationships and muted empty-value cards excluded from Random) is approved and merged (PR #12, `15e2055`). Redesign 12 (field-type conversions) was cancelled by the user before implementation: existing field types stay locked, and manual creation/transfer/archive is preferred. Redesign 13 (adaptive previews) is approved and merged (PR #13, `cfda0ef`). Redesign 14 is in progress: R1 implements creation validation, timestamps, fixed comparison tie-breakers, bulk deletion, frozen-session swipe navigation and quick field editing. R2 refines detail swipe recognition and animation, uses double-tap quick editing, highlights the sorted field and gives edit screens a top-entering transition. R3–R4 refine text focus and keep detail actions active during transitions; core refinements are approved. R5 implements relative Date sorting (approved). R6 implements Image(s), gallery and portable ZIP backups. R7–R14 refine image viewing, reorder anchoring, blocked-swipe feedback, animated images and GIF badges; R14 was visually approved. R15 implements Date(s) reminders and the shared segmented control, pending build/device validation. Subsequent increments address profile identity, backup metadata/indicators and automatic backup, first-launch language/theme selection and Contact. Maintain the manual test profile throughout future redesigns. The roadmap can evolve; the app is treated as unreleased during development, so historical database/backup compatibility is no longer mandatory. Optional per-date reminders are implemented in R15, pending validation. The historical increments below document earlier development, not new requirements.

### Next redesign: synchronization before public release

Redesign 14 R36 reviews backup limits (32 GiB expanded content; device large-transfer validation pending). Interactive tutorials were cancelled; only the first-launch language/theme selection and brief replayable introduction remain. Complete Redesign 14 regression testing and merge before beginning Redesign 15.

Redesign 15: one shared logical profile on multiple devices, backed by independent offline Room databases and the existing private Drive namespace. Plan immutable, idempotent change identities, causal ancestry and deletion records; reconcile concurrent compatible changes automatically and explicitly resolve genuinely conflicting changes without silently choosing by device clocks. Do not share a live SQLite file or overwrite one mutable remote database. Preserve recoverable historical backups separately from synchronization. Join an existing profile explicitly; retain independent profiles and account/debug/release isolation. Device language, theme, introduction acknowledgment, permission and reminder activation remain local; content, original image references and reminder configuration synchronize. Design retention so long-offline devices and unresolved conflicts retain required ancestry; restore an older backup as an explicit new synchronized change, not a stale head. Validate deterministic convergence, interruption, concurrent edits/deletions, ordering and template invariants, offline recovery, image integrity, conflicts, reminders and two real devices before release. This is planned behavior, not an implemented synchronization feature.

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

Increment 15 adds card creation, viewing, editing, permanent deletion and all field selectors, with original creation order for collections (Room schema 2). Increment 16 adds shaped/centred Card View panels, Month Year, current-year defaults for new Year Period values, rating deletion protection and clearer field removal feedback. Increment 17 adds live search, typed sorting, Random, collection navigation state, full rating-scale locking and Card View color/month-label refinements. Increment 18 adds immediate sorting, persistent Status filters (schema 3), hidden missing sort values, expandable search, red deletion buttons and field-label refinements. Increment 19 adds versioned profile import/export and moves Secondary preview to the top of the template editor. Increment 20 unifies Year, Month Year and Years into Date/Dates, adds optional day precision, preserves old data through Room schema 4 and imports version-1 and version-2 backups. Home now displays Rating List. Increment 21 unifies Year Period into Period, adds Periods with flexible endpoint precision, newline-separated lists in Card View, Room schema 5 and backup version 3 (versions 1 and 2 remain importable). Increment 22 merges singular/plural Date and Period fields, starts new periods empty, and preserves all values with Room schema 6 and backup v4. User confirmed profile backup works on device. Next: final device testing, then signing and legacy list conversion. At that milestone, final visual matching against the [Figma design](design/RatingList.fig) remained pending. Device tests include `CollectionOrderMigrationTest` and `CollectionRepositoryTest`.

Increment 23 adds shared directional scroll hints for screens, archives, editors, selectors and the profile replacement dialog. Device validation pending.

Increment 24 replaces the directional chevrons with conditional fading edges, including selector dialogs; device validation pending.

Increment 25: pre-release review of the complete committed project, search normalization optimization and Git signing-file safeguards. See `PRE_RELEASE_REVIEW.md`. No schema or dependency changes.


R21 implements the local profile identity, revision and backup protection foundation. Actual Android verification is pending. Next: optional Google Drive backups with safe immutable per-profile history; then first-launch language/theme selection and Contact. Do not conflate local coverage with remote backup state or automatically restore remote data.

### Current R23 continuation

Google Drive backup implementation is present. The user confirmed live authorization, import, editing, automatic backup after two minutes, uninstall/reinstall, reconnection and successful restoration of the edited profile on the original phone. Second-device validation is deferred because the local ADB server failed even without a phone connected. Profile identity, manual backup protection, reminders and Home refinements remain approved. R24 first-launch language selection was approved by the user. R25 implements Contact; R26 sets the dedicated public address. R26 Contact was approved. R27–R30 tutorials were cancelled by the user; R32 removes their implementation, retains the R28 first-launch theme selection and the independent R31 save/navigation safeguards. Next: backup size-limit review, final regression and merge. Before release, review the manual backup size limit and conservative retention of unused cloud image blobs; do not silently relax validation or delete remote images.

### R32 — onboarding without tutorials

Language and color-theme selection lead directly to Home. No automatic tutorial, replay menu, or tutorial-specific interaction restriction remains. The ordinary editor autofocus behavior is restored. The post-save navigation safeguards remain pending device verification. Backup-size review remains open; no limits have changed.

### R33 — informational welcome only

The full tutorial cancellation remains in force. After language and theme selection, a mandatory brief welcome describes the app; an optional Advanced options page explains four existing gestures. Both are replayable through a single Home Introduction entry. No tutorial engine or editor restrictions. Backup-size review and final regression/merge remain open.
