# Rating List

An offline-first Android application for maintaining customizable personal collections of films, series, anime, games, or any other items.

**[Download Rating List (latest release)](https://github.com/ValentinGuillon/rating_list/releases/latest)**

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

Redesign 14 — Additional refinements and features. Redesigns 1–11 and 13 are approved and merged; Redesign 12 was cancelled. The nine current selectable types are Text, Notepad, Number(s), Date(s), Period(s), Duration(s), Choice, Tags and Image(s). Choice replaces the former Rating and Status types: each field defines its own ordered options, cards select one option or `-` (absence), and selections retain stable option IDs. Existing choices can be renamed, reordered, added and removed even when in use. Removing a used choice clears affected selections only after confirmation; if no active or archived value remains, the card is deleted with an explicit summary warning. Any field type can be Primary; changing the role preserves the values. Redesign 4's unified Before/After summary, duplicate and archive flows remain in place. All cards contain at least one active or archived value.

Tags store ordered free-entry labels, not template options. Autocomplete matches case-insensitively, but typed confirmation preserves capitalization. Selecting a suggestion uses its exact spelling; `Com` and `com` are distinct labels. Suggestions come only from saved card values; unused tags disappear automatically. Add, edit, reorder and remove tags in a card; choose multiple tags in Search with Any (OR) or All (AND) matching, including nonsortable fields through Advanced search. Default sorting uses the alphabetically earliest tag, with First as an alternative and missing values last.

Number(s), Date(s), Period(s), Duration(s) and Tags use compact rows with reorder and confirmed removal controls, followed by one Add action. Number(s) retains direct, button-height inline editing: Add appends and focuses a blank row, and blank draft rows are discarded on save. Date(s), Period(s) and Duration(s) open staged entry editors and append only a confirmed nonempty selection. All four types preserve saved order and repeated values. Numbers retain exact decimal and fraction precision; for example, `2/4` stays displayed as `2/4`. Numerically equal values retain distinct duplicate identities and sort in ascending order as `2/4`, `1/2`, `0.5` (the reverse order in descending mode). Default numerical sorting uses the first saved number. Date(s) supports any contiguous span of Year through Second, with no inferred components, including yearless calendar dates and time-only values. Saved components open selected and scrolled into view. An empty Year preselects the current or nearest legal year; other empty component lists start at the top without a selection. The year picker retains direct input and BC/AD, without decade-jump buttons. Calendar and time portions are separated by a comma, while period endpoints retain their dash. The component picker enforces valid dates and offers Now; an independent Home menu setting switches 24-hour/12-hour display and selection. Date and Period start sorting keep coarsest-component groups in fixed order and reverse chronology within each. Period(s) shares the staged Date(s) picker for Start and End, supports different finest precision and arbitrary years, and preserves incompatible End contents while the user repairs them. Automatic component progression stops at an already populated finer component. Present is a dynamic End available for a year-bearing Start; Now is a fixed capture. Card View displays calendar durations or, for ambiguous yearless day/time periods, possible elapsed-duration ranges. Month-only yearless periods display months without a redundant day equivalent.

Duration(s) stores independent nonnegative whole quantities of years, months, days, hours, minutes and seconds, preserving explicit zeros and entered units. Its six labelled compact inputs match the 48 dp clear buttons at normal font scales and preserve numeric IME navigation. Normalize is voluntary: decompose the exact average Gregorian seconds into the largest available units, including months and years, with no rounding or loss of comparison magnitude. Comparisons use the same convention and the first saved duration, longest first by default. Equivalent amounts in different units remain distinct duplicate identities.

Room schema 15 and portable profile format 19 are the current development formats. R21 adds transactional profile identity and backup coverage. The app does not migrate earlier schemas or directly import earlier backup formats. Updating from R20 requires an explicit **debug-only** reset; export and preserve anything important first. For an app-produced format-18 JSON or ZIP, the optional offline `tools/upgrade_profile_18.py OLD NEW` converter creates a separate format-19 backup with a new lineage, preserving all collection values and original image bytes. Never clear the release application. Preserve official schema 14 from the prior Android build; generate schema 15 with KSP, never by hand.

Added sorts latest-created cards first, with localized timestamps in previews. Historical imports may supply an explicit unknown timestamp (`null`); such cards are muted, sorted last and excluded from Random only when sorting by Added. The compact Options control provides type-specific entry strategies and Period Start/End/Duration axes. Normal Search targets the selected sort field (Primary for Added); Advanced search combines criteria across any active fields, including nonsortable fields. Choice supports arbitrary multiple options (OR), Tags supports Any/All, and numeric, date, period and duration criteria use typed matching. Criteria on different fields combine with AND. The fixed search button shows the number of active fields. Search survives sort changes except when only the Primary criterion is active. Empty sort values remain last, visibly muted but interactive, and are excluded from Random. See [Advanced search manual exercises](ADVANCED_SEARCH_TESTING.md). Redesign 11 was approved and merged.

Redesign 13 removes preview text truncation, adapts the highlighted Secondary to the available width, and shows every saved entry on its own line in Primary, Secondary and additional sorting previews. Each Period shows its endpoints followed by its localized duration/range in parentheses. Sorting strategies affect card order, not preview contents. Existing field types remain locked; Redesign 12 was cancelled. Redesign 13 was approved and merged (PR #13, `cfda0ef`). Redesign 14 R1 adds creation validation, bulk card deletion, frozen-session swipe navigation and single-field editing. R2 adds double-tap quick editing, diagonal swipe tolerance, simultaneous page slides, sorted-field highlighting and top-entering editors (creation still enters from below). R3–R4 place the caret at the end on focus gain and keep detail actions active during transitions. The user approved the core refinements. R5 adds Future/Past Date sorting with closest/farthest order, recurring partial dates and strategy-dependent Random eligibility. R5 was approved. R6 adds Image(s), original-file storage, a gallery and portable image ZIP backups. R7 removes extra viewing side margins and follows moved entries while reordering all six multi-entry types. R8 adjusts the reorder-test setup. R9 adds blocked-swipe edge fades, animated main GIF/WebP images and ripple-free detailed image taps. R14 labels still-rendered GIFs, without changing animated playback. R14 was visually approved. R15 adds optional per-date reminders, the Home bell with Upcoming/Inactive tabs, grouped notification navigation and contiguous segmented Start/End controls. R15–R20 reminders and Home refinements were approved; R21–R22 add the approved profile identity and backup protection, and R23 adds optional Google Drive backup (live same-device authorization, automatic backup and reinstall restoration confirmed by the user). R24 adds the user-approved first-launch language selection. R25 adds Contact; R26 configures the dedicated public support address; R32 retains the first-launch theme selection and cancels tutorials. R33 adds a short, replayable informational welcome and optional gesture explanation, without tutorial state or guided actions.

## Project documentation

- [Functional specifications](SPECIFICATIONS.md)
- [Architecture](ARCHITECTURE.md)
- [Database plan](DATABASE.md)
- [Design system](DESIGN.md)
- [Figma design file (.fig)](design/RatingList.fig) — editable snapshot; download and import into Figma.
- [Roadmap](ROADMAP.md)
- [Changelog](CHANGELOG.md)

Source code and personal data are independent. The Git repository stores source code; the profile import/export feature transfers personal data between phones.

Backups contain personal data in plain-text JSON or an unencrypted ZIP with original image files; save them in a private location and keep them outside the source repository. The import dialog offers to export the current profile first; import replaces rather than merges collections.

## Manual testing profile

Redesign 4 replaces the generic final template question with a localized, color-coded side-by-side comparison of the complete before/after template, including net changes and deletion consequences. Both comparison columns retain their actual order. Unmoved fields share rows by ID; added/removed fields leave blank opposite cells, and deliberately moved fields have separate blue rows for their old and new positions. Archives and restorations appear only once; permanent deletions of already archived fields appear in a distinct full-width red section above the Before/After comparison. Use the synthetic [rating-list-test-profile.json](app/src/androidTest/assets/rating-list-test-profile.json) to exercise current behavior without manually recreating collections/cards. Import it from the debug app's Home → menu → Import / Export → Import profile. **Import replaces the entire current profile**; export anything you want to keep first. Leave preference restoration unchecked to keep your current language, theme and time format. See [Testing profile](TESTING.md) for the fixture inventory and suggested checks. For Image(s), also use the [image test profile](app/src/androidTest/assets/rating-list-test-profile-images.zip), which retains the text fixture and adds two image collections (125 cards total). Both are instrumentation assets, not production seed data.

Rating List is treated as an unreleased application under development. Current-format export/import and transactional data integrity are required; maintaining compatibility with earlier development databases and backups is no longer a requirement. A future schema update may require resetting debug data, with explicit notice. Historical migration paths were removed in Redesign 5; older development data is not automatically deleted or converted.

Redesign 14 R17 makes collection order editable: long press a Home collection, move it with stacked arrows, and save with the check. The standard return-arrow icon discards staged changes after confirmation if needed (R22). Newly created and restored collections append. The Home reminder bell reflects actual active reminders; Reminders enters from the left and Archives from below. Existing schema 14 and profile format 18 remain compatible.

Redesign 14 R19 moves reminder configuration directly to Card View. Tap the aligned bell beside a saved Date(s) entry; filled means scheduled, plain outline means configured inactive, crossed outline means not configured (R20). No reminder controls remain in the full or quick editor. Confirm saves only that reminder; ordinary date edits still preserve occurrence identity. Schema 14 and profile format 18 are unchanged.


Redesign 14 R21 introduces the amber backup-needed action immediately left of Home overflow. Fresh empty profiles have no warning. Actual collection/card/template/order/archive/image/reminder changes advance the content revision; sorting, searching, preferences and local reminder activation do not. Successful export of the exact current revision clears the indicator. Import displays the recorded backup time, requires a new successful protective export before replacing any nonempty profile, and never activates imported reminders automatically. The same profile ID survives intact restoration; independent content state IDs and backup IDs distinguish diverging edits. Google Drive is not implemented in R21.

### Optional Google Drive backups (R23)

Import / Export offers account connection, automatic backups, Back up now and explicit restore history. The app remains fully usable offline and without an account. See [Google Drive setup and validation](GOOGLE_DRIVE_SETUP.md) for developer OAuth registration, safety rules and limitations. Schema 15 / profile format 19 are unchanged.


### First launch (R24/R28/R33)

Before normal navigation, a successful settings read with no recognized stored language shows a bilingual choice: **Choose your language / Choisissez votre langue**, with **English** and **Français** buttons. One tap saves the existing DataStore language key. If the color theme has not been explicitly selected, choose Light mode or Dark mode in the selected language. After both choices are persisted, show a short welcome explaining customizable collections, images, animated GIFs and date reminders. Done opens Home; Advanced options opens an optional page describing long-press collection reordering and card selection for deletion, swiping in Card View, and double-tap quick editing. Only Done exits the information screens; Back does not dismiss them and no unrelated app controls are present. The welcome is acknowledged once per installation in local settings, independently of profile backup/import. Existing installations without the acknowledgment also see it once. Home > Introduction replays both pages on demand, without altering startup choices or profile state. Existing explicit English/French selections (including restored settings) bypass the screen; installations that never stored a selection are asked once. Existing explicit theme choices and completed theme setup are respected; the clock preference is unchanged. The Home EN/FR toggle and optional preference restoration still work. An initial read failure shows bilingual retry information and disables selection until the store can be read; after an already confirmed language, a transient read failure does not replace the current navigation. No account or permission is requested by this screen. The choice is not a content revision, and portable profile format 19 is unchanged. No tutorial or demonstration data is created.


### Contact (R25)

Home → menu → Contact opens the localized support message and clickable public address. The dedicated public mailbox `ratinglist.app@gmail.com` is configured in `app/src/main/res/values/contact.xml` (`contact_email`). Never use a user's connected Google account, private recovery email or credentials. A missing/invalid address shows a localized unavailable message instead of opening a draft. Tapping the configured address opens an email application via a recipient-only `mailto:` intent; it does not attach a profile, send automatically or request permissions. If no email application can be opened, the dialog remains available and displays a localized error. No profile or preference changes are made.

### Backup capacity

Current backups support up to 32 GiB of combined expanded profile JSON and original images (up to 32 MiB JSON, 100,000 unique images, 64 MiB and 100 million source pixels per image). Manual ZIPs allow an additional 256 MiB of container overhead. Available local staging space, document-provider limits and Google Drive storage quota can reduce practical capacity. Drive backup history is not yet multi-device synchronization.
