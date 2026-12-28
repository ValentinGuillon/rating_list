# Rating List

An offline-first Android application for maintaining customizable personal collections of films, series, anime, games, or any other items.

Rating List is an original idea and concept by Valentin Guillon, developed entirely with the assistance of artificial intelligence (ChatGPT).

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

Redesign 11 — Advanced sorting, filtering and searching. Redesigns 1–10 are approved and merged (Redesign 10: PR #11). The eight current selectable types are Text, Notepad, Number(s), Date(s), Period(s), Duration(s), Choice and Tags. Choice replaces the former Rating and Status types: each field defines its own ordered options, cards select one option or `-` (absence), and selections retain stable option IDs. Existing choices can be renamed, reordered, added and removed even when in use. Removing a used choice clears affected selections only after confirmation; if no active or archived value remains, the card is deleted with an explicit summary warning. Any field type can be Primary; changing the role preserves the values. Redesign 4's unified Before/After summary, duplicate and archive flows remain in place. All cards contain at least one active or archived value.

Tags store ordered free-entry labels, not template options. Autocomplete matches case-insensitively, but typed confirmation preserves capitalization. Selecting a suggestion uses its exact spelling; `Com` and `com` are distinct labels. Suggestions come only from saved card values; unused tags disappear automatically. Add, edit, reorder and remove tags in a card; choose multiple tags in Search with Any (OR) or All (AND) matching, including nonsortable fields through Advanced search. Default sorting uses the alphabetically earliest tag, with First as an alternative and missing values last.

Number(s), Date(s), Period(s), Duration(s) and Tags use compact rows with reorder and confirmed removal controls, followed by one Add action. Number(s) retains direct, button-height inline editing: Add appends and focuses a blank row, and blank draft rows are discarded on save. Date(s), Period(s) and Duration(s) open staged entry editors and append only a confirmed nonempty selection. All four types preserve saved order and repeated values. Numbers retain exact decimal and fraction precision; for example, `2/4` stays displayed as `2/4`. Numerically equal values retain distinct duplicate identities and sort in ascending order as `2/4`, `1/2`, `0.5` (the reverse order in descending mode). Default numerical sorting uses the first saved number. Date(s) supports any contiguous span of Year through Second, with no inferred components, including yearless calendar dates and time-only values. Saved components open selected and scrolled into view. An empty Year preselects the current or nearest legal year; other empty component lists start at the top without a selection. The year picker retains direct input and BC/AD, without decade-jump buttons. Calendar and time portions are separated by a comma, while period endpoints retain their dash. The component picker enforces valid dates and offers Now; an independent Home menu setting switches 24-hour/12-hour display and selection. Date and Period start sorting keep coarsest-component groups in fixed order and reverse chronology within each. Period(s) shares the staged Date(s) picker for Start and End, supports different finest precision and arbitrary years, and preserves incompatible End contents while the user repairs them. Automatic component progression stops at an already populated finer component. Present is a dynamic End available for a year-bearing Start; Now is a fixed capture. Card View displays calendar durations or, for ambiguous yearless day/time periods, possible elapsed-duration ranges. Month-only yearless periods display months without a redundant day equivalent.

Duration(s) stores independent nonnegative whole quantities of years, months, days, hours, minutes and seconds, preserving explicit zeros and entered units. Its six labelled compact inputs match the 48 dp clear buttons at normal font scales and preserve numeric IME navigation. Normalize is voluntary: decompose the exact average Gregorian seconds into the largest available units, including months and years, with no rounding or loss of comparison magnitude. Comparisons use the same convention and the first saved duration, longest first by default. Equivalent amounts in different units remain distinct duplicate identities.

Room schema 12 and portable profile format 15 are the current development formats. The app does not migrate earlier schemas or import earlier backup formats. Redesign 11 adds persistent card creation order, sorting strategy and field-scoped search criteria. Updating from Redesign 10 requires an explicit **debug-only** reset; export anything important before updating. Never clear the release application. The official schema 12 export is committed from the actual Android build. Redesign 13 retains schema 12 and profile 15; no reset is required when updating from Redesign 11.

Added sorts earliest-created cards first. Historical imports can explicitly retain an unknown card creation order (`null`); such cards are muted, sorted last and excluded from Random only when sorting by Added. The compact Options control provides type-specific entry strategies and Period Start/End/Duration axes. Normal Search targets the selected sort field (Primary for Added); Advanced search combines criteria across any active fields, including nonsortable fields. Choice supports arbitrary multiple options (OR), Tags supports Any/All, and numeric, date, period and duration criteria use typed matching. Criteria on different fields combine with AND. The fixed search button shows the number of active fields. Search survives sort changes except when only the Primary criterion is active. Empty sort values remain last, visibly muted but interactive, and are excluded from Random. See [Advanced search manual exercises](ADVANCED_SEARCH_TESTING.md). Redesign 11 was approved and merged.

Redesign 13 removes preview text truncation, adapts the highlighted Secondary to the available width, and shows every saved entry on its own line in Primary, Secondary and additional sorting previews. Each Period shows its endpoints followed by its localized duration/range in parentheses. Sorting strategies affect card order, not preview contents. Existing field types remain locked; Redesign 12 was cancelled. No storage changes are needed. Redesign 13 device validation is pending.

## Project documentation

- [Functional specifications](SPECIFICATIONS.md)
- [Architecture](ARCHITECTURE.md)
- [Database plan](DATABASE.md)
- [Design system](DESIGN.md)
- [Roadmap](ROADMAP.md)
- [Changelog](CHANGELOG.md)

Source code and personal data are independent. The Git repository stores source code; the profile import/export feature transfers personal data between phones.

Backups contain personal data in plain-text JSON; save them in a private location and keep them outside the source repository. The import dialog offers to export the current profile first; import replaces rather than merges collections.

## Manual testing profile

Redesign 4 replaces the generic final template question with a localized, color-coded side-by-side comparison of the complete before/after template, including net changes and deletion consequences. Both comparison columns retain their actual order. Unmoved fields share rows by ID; added/removed fields leave blank opposite cells, and deliberately moved fields have separate blue rows for their old and new positions. Archives and restorations appear only once; permanent deletions of already archived fields appear in a distinct full-width red section above the Before/After comparison. Use the synthetic [rating-list-test-profile.json](app/src/androidTest/assets/rating-list-test-profile.json) to exercise current behavior without manually recreating collections/cards. Import it from the debug app's Home → menu → Import / Export → Import profile. **Import replaces the entire current profile**; export anything you want to keep first. Leave preference restoration unchecked to keep your current language, theme and time format. See [Testing profile](TESTING.md) for the fixture inventory and suggested checks. It is an instrumentation asset, not production seed data.

Rating List is treated as an unreleased application under development. Current-format export/import and transactional data integrity are required; maintaining compatibility with earlier development databases and backups is no longer a requirement. A future schema update may require resetting debug data, with explicit notice. Historical migration paths were removed in Redesign 5; older development data is not automatically deleted or converted.
