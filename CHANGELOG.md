# Changelog

## Field-system redesign 13 — Adaptive card previews

- Redesign 12 (field-type conversions) was cancelled before implementation; retain the existing type lock and manual field replacement workflow.
- Show complete Primary and Secondary values for every field type, using natural wrapping without ellipsis. Keep a short highlighted Secondary beside the Primary and move longer or multiline values to a full-width badge below the main text. Measure actual typography and available width.
- R2: supersede the representative-only preview from R1. Show all saved entries on separate lines for Primary, Secondary and additional sorting fields, preserving order, repetitions, number representation, date precision, Tags spelling and Duration units. Every Period includes both endpoints and its calculated duration/range in parentheses, including unavailable durations. The browser shares one clock between sorting and previews. Restore the original Redesign 11 sorting implementation; sorting does not change preview contents. Never duplicate a Primary or Secondary value.
- R3: keep longer/multiline Secondary values below the main text, but let the badge wrap its content, aligned to the right with centered text and bounded by the available card width. Preserve the inline layout for short single-line values.
- R4: left-align text inside every Secondary badge, retaining the R3 content width, right alignment and inline placement rules.
- Preserve sorting/search, Added, Random, muted interaction, card details, all stored values and the existing synthetic profile. Schema 12 and profile 15 are unchanged. Add complete-value and preview-layout regressions; remove the R1-only representative-projection tests for the superseded API. Android validation pending.
- Redesign 14 is reserved for separately agreed refinements and possible new features.

## Field-system redesign 11 — Advanced sorting, filtering and searching

- Approved and merged in PR #12 (`15e2055`); official schema 12 export committed.

- Add persistent per-collection card creation order and Added sort; retain compact controls with type-specific Options.
- R9: give quick Text/Notepad search its own fixed square X button on the right, disabled when the input is empty. Preserve other field criteria and the existing search focus behavior.
- R8: complete the compact multi-entry layout for Number(s), with direct button-height inline inputs, Up/Down and confirmed removal in each row, one trailing Add, and no placeholder on an empty field. Add appends and focuses an input; blank drafts are omitted on save. Preserve exact fraction/decimal validation and duplicate-primary feedback. No storage or profile changes.
- R7: extend Tags-style staged append rows to Duration(s). Keep Number(s) unchanged. Share the compact input layout with search for all six duration components, including numeric IME Next/Done and invalid-input feedback; preserve explicit zeros and fixed Normalize. No storage or profile changes.
- R6: Date(s) and Period(s) card editing uses Tags-style compact rows with value, Up, Down and ×, plus a single trailing Add. Stage appends without placeholders; cancellation and empty new selections leave the list unchanged. Preserve repeated entries, positional moves/removal, automatic component progression, and the Number/Duration layouts. No storage or profile changes.
- R4: use compact, button-height search inputs without floating-label insets; show only the field name for inactive structured rows in Advanced search. Apply and close single-group sorting Options immediately; keep Period Options staged. Date bounds and Period intervals used for searching return to their overview after every component selection; card-editor progression remains unchanged.
- R3: use the same square Search button for the magnifier and active-field count; place a square Advanced search icon directly beneath it, alongside quick search. Align advanced text and structured search rows with separate vector clear buttons. Put Present above Now in the fixed Period(s) shortcut area.
- R2: allow explicit unknown creation order for historical imports, preserving it through editing and backup restore. Unknown-order cards remain interactive but muted, last in both Added directions and ineligible for Random in Added. Clarify the quick-search conditional with explicit braces to resolve the reported Android lint indentation error. The unreleased schema 12 and profile 15 now include nullable card order; regenerate the official schema export on the device build.
- Add field-scoped typed search shared between quick and staged Advanced search, multi-option Choice OR and Tags Any/All, inclusive bounds and five period relationships. Count active fields in the fixed search button. Preserve criteria on target changes except sole Primary; reset clears all.
- Mute empty sort values without disabling card interaction; exclude them from Random. Preserve Primary ties and Default/Reverse mode.
- Advance to schema 12 and profile 15; explicit debug reset required. Expand fixture with Advanced search lab and reproducible search exercises. Android validation successful at R9; R10 warning cleanup merged with user approval.

## Field-system redesign 10 — Duration(s)

- Approved and merged in PR #11 (`10cf3ae`).

- Add the eighth selectable type with six independent nonnegative arbitrary-precision units, ordered repeated entries and explicit-zero preservation. Use the existing typed text payload and share entry controls, localized plural resources, Primary/Secondary behavior and backup validation.
- R5: replace the horizontal overflow markers with small outward-pointing triangles so they cannot be confused with field separators. Preserve fading edges, theme contrast and layout; verify triangle orientation across blank gaps.
- R4: retain fading scroll edges and add passive, theme-colored edge markers to the shared scrolling modifier so overflow remains visible across blank gaps, including sorting lists and component editors. Keep viewport geometry and touch behavior unchanged; add lazy/non-lazy visual regressions.
- R3: pin Normalize, Now and Present below the scrolling component rows and above Cancel/Confirm. Preserve their existing enablement and staged behavior; extend layout regressions.
- R2: extend voluntary Normalize across all six units using the exact Gregorian-average comparison magnitude, decomposed largest first with no rounding. This supersedes the initial fixed-ratio-only R1 rule. Clear redundant zero units only on request; all-zero becomes zero seconds. Keep stored encoding and actual Period(s) calendar arithmetic unchanged.
- Compare first saved durations by exact average Gregorian seconds, longest first by default. Preserve distinct representation identities and existing missing-last/Primary tie rules.
- Retain Room schema 11, advance current-only profile to 14 and expand the deterministic test profile to 101 cards. No debug reset or dependency changes. Add domain, repository, backup, reopen and Compose regression tests; Android verification pending.

## Field-system redesign 9 — Period(s), Present and duration ranges

- Approved and merged in PR #10 (`887064c`). R4 cleaned safe inspection warnings without changing behavior; the official schema 11 is committed.

- R3: separate calendar and time portions with a comma; retain the period endpoint dash. + Date and + Period insert below and immediately open the new entry dialog. Remove year-list decade jumps. Preselect saved values and an empty Year only; other empty component lists open unselected at the top with Confirm disabled. Update shared picker and entry regression tests and current documentation. No storage, schema or fixture changes.
- R2: correct the existing Date component-layout regression expectation to stop progression at an already filled Day.

- Reuse the six-component Date(s) picker for both endpoints in one staged Start/End editor. Preserve incompatible End values until repaired, and advance only into an empty finer component in both date and period editors.
- Support all contiguous precisions and arbitrary BC/AD years. Fixed Now and dynamic Present are distinct. Minimum finer components, exact Gregorian arithmetic, one-cycle yearless wrap, and valid-context duration ranges replace the old inclusive-end convention.
- Display localized calendar durations or natural elapsed ranges beneath each period in Card View; no redundant day equivalents. Earliest-Start sorting uses fixed coarsest-component groups. Identity remains exact and independent of elapsed duration.
- Advance semantic Room schema to 11 (unchanged physical tables) and current-only profile format to 13. Explicit debug reset is needed; no migrations or destructive fallback. Extend the synthetic fixture to 85 cards and add domain, repository, backup, reopen and Compose regression tests. Subsequently approved on device and merged.


## Field-system redesign 8 — Date(s), flexible precision and time format
- R9: distinguish decimal and unreduced fraction representations in duplicate detection. Compare numerical values exactly, then order equal fractions by larger denominator first, before decimals in ascending order. Preserve existing storage and profile format.
- R8: suppress inline duplicate Primary warnings and amber outlines for already accepted values in existing cards. Apply the same typed comparison to inline feedback and save confirmation for every field type.
- R5: add direct year entry and an inline BC/AD toggle alongside the scrolling selector. Preserve exact arbitrary-precision years, localized era labels, chronological sorting and Gregorian leap validation. Profile v12; schema 10 unchanged. Expand the test fixture to 74 cards.

- Extend Date(s) to any nonempty contiguous span of Year, Month, Day, Hour, Minute and Second, including yearless dates and time-only values. Validate calendar days, preserve precision, and keep repeated entries in saved order.
- Preselect and scroll to the saved value or current local date/time component in each Date component picker (nearest legal value when necessary). Confirm accepts the preselected value; tapping another choice still advances immediately. Opening or canceling a picker never stores a component.
- Use a compact Select/value button opening a scrollable staged component dialog with one component per row, always-visible vector X actions in a fixed-width column on the right (enabled only on populated boundaries), automatic progression to the next finer component after choosing a value, and a Now shortcut. Keep the legacy Period(s) picker/validation unchanged until Redesign 9.
- Persist an independent 24h/12h setting (24h default), apply it to selectors and display/search, and include it in optional profile preference restoration.
- Sort dates by fixed coarsest-component groups, with chronological reversal within groups and missing finer parts compared at their legal minima; retain the earliest member strategy for now.
- Keep Room schema 10 and existing date tokens valid; use current-only profile format 11 and an expanded 70-card fixture. Add domain, repository, preference, codec and UI regression coverage. Device validation pending.

## Field-system redesign 7 — unified multiple-entry editing and Number(s)

- Replace the scalar Number value with an ordered list of exact decimals. Preserve order and repetitions for Date(s) and Period(s) as well. Keep Tags' separate autocomplete and uniqueness rules.
- Share add-below, up/down and confirmed index-specific removal controls; start/return to one empty entry, discard blank placeholders on save, and retain valid calendar endpoint constraints and staged card edits.
- Display lists in saved order, use the first number for numerical sorting, and retain existing date/period sort strategies until Redesign 11. Primary duplicate comparisons preserve multiplicity without considering order.
- Keep Room schema 10, advance current-only profile format to 9, and refresh the deterministic manual test fixture with repeated, nonchronological entries. No debug reset or dependency changes. Add domain, repository, backup and Compose regressions, and clarify saveable immutable list state in the editors.

- R2: correct the browsing test fixture to use the canonical numeric encoder. R3: insert new entries below their row, place input and vector arrows above Add and Remove, use vectors for all reorder actions, and omit redundant empty-new-card feedback while keeping Confirm disabled.
- R4: support exact fractions alongside decimals, retain their unreduced display representation, reject zero denominators, and compare with exact rational arithmetic. Extend the test fixture to 64 cards and advance the current-only portable profile to format 10; Room schema 10 stays unchanged.

## Field-system redesign 6 — Tags

- Add ordered free-entry Tags with field-scoped case-insensitive autocomplete, exact case-sensitive label creation and draft-local edits. Preserve punctuation and entry order, prevent duplicate keys, and derive vocabulary from saved values so unused labels disappear.
- Support Tags as Primary/Secondary, alphabetical first-tag sorting, Any/All filters and automatic cleanup of unused selected filter keys. Preserve Choice and existing archive/empty-card rules.
- Advance to current-only Room schema 10 and profile format 8 for persistent tag filters. Refresh the synthetic 60-card profile and regression tests. Device validation pending.

## Field-system redesign 5 — Choice

- Replace Rating and Status with a single ordered Choice field. A card can store one option ID or no value (`-`). Keep the default rating preset for convenience.
- Permit edits to used options, preserving IDs through renaming and reordering; confirmed removal clears affected selections and deletes only cards losing their last stored value. Integrate exact counts with the existing template summary and preserve archived values.
- Sort by option order and filter by individual choice ID; retain valid filters through rename/reorder and clear deleted filters.
- Advance to Room schema 9 and portable profile format 7. As an unreleased development app, use only the current schema/profile with explicit debug reset; replace historical migration tests with current-schema reopen coverage. Refresh the synthetic profile (53 cards) and add regression tests.
- Credit the original concept and entirely AI-assisted development in the README, not in the app.

## Field-system redesign 4 — template modification summary

- R8: separate permanent deletions of previously archived fields into a compact full-width red section above the active comparison, with individual usage counts, a shared loss warning and a divider. Ordinary archive/restore transitions remain inline.

- R7: remove the redundant Archive changes section. Archive and restore transitions remain in the main comparison; permanently deleted previously archived fields appear once as unnumbered red Before rows, preserving usage and deletion warnings.
- R6: preserve both actual comparison orders; split deliberately moved fields into separate blue old/new rows with blank counterparts and counterpart-position details. Align remaining fields by stable ID without guessing ambiguous movement attribution.
- R5: pair the same field by stable ID in both comparison columns. Leave missing counterparts blank and preserve actual position numbers; keep duplicate names independent.
- R4: replace grouped net-change entries and the separate order table with one aligned Before/After comparison of the complete active template. Inline role, Sortable and rating changes; show affected archive records and retain explicit deletion warnings. Stable-ID highlighting leaves merely displaced fields neutral.

- R3: display retained-field order before and after in aligned, equal-width columns; wrap long labels and keep deliberate-move highlighting.

- R2: forbid fully empty cards, confirm deletion when clearing the last value, preserve archive-only cards by explicit choice, report cards emptied by permanent field deletion, and highlight only attributable net field moves. Refresh the synthetic fixture without empty cards.

- Show a scrollable net-change summary in the existing final template confirmation: green additions, red archives/deletions and blue modifications/restorations, with explicit localized labels and affected-card counts. Compare stable IDs and saved labels, not editor action history.
- Include collection/field renames, Primary/Secondary, sortable changes, retained-field order and unused Rating-scale additions, deletions, renames and reordering. Preserve duplicate warnings and explicit archive recovery. Unchanged/reverted drafts close without writing.
- Add synthetic manual test profile (9 collections, 51 cards), reproducible generator, current-format import/round-trip instrumentation and domain/UI regressions. No production seed data, schema or backup-format changes.
- Treat the project as unreleased development: historical database/backup compatibility is no longer required for future redesigns. Existing migration code is unchanged in this increment.

## Field-system redesign 3 — interchangeable Primary fields

- Add the Primary selector above Secondary; select any current field type, move it first, lock sorting and clear Secondary when promoting it. Previous Primary fields retain their data and become ordinary editable fields.
- Allow empty Primary and completely empty cards. Store all card values uniformly, preserve stable IDs and use typed duplicate detection, localized visible-value search and typed default sorting.
- Migrate Room 7 to 8, including archived collections, and write portable profile v6 while reading v1–v5. Rebuild dependent tables without disabling foreign keys or using destructive fallback.
- Add domain, repository, migration, backup and Compose regressions. Local standalone domain and SQLite migration checks passed; Redesign 3 was subsequently accepted by the user after device testing and merged in PR #4.

## Field-system redesign — duplicate names and archive recovery

- Permit same-name collections, cards and fields, including fields of the same type. Stable IDs remain unique; database migration 6→7 relaxes only the three name indexes.
- Show informational duplicate collection/card feedback and confirmation-time warnings for newly introduced duplicate template fields. Distinguish duplicate selector entries by position and type.
- Offer explicit Restore or Ignore when a new collection/field name matches archives; multiple matches can be selected individually. Preserve original IDs and values on Restore, and create separate objects on Ignore.
- Include empty sort values at the end in either direction for every field, using default Primary ordering for the empty group. Show a separate non-primary field usage count and retain explicit filtering. The Text primary value remains required until the primary-field redesign.
- Require explicit confirmation for duplicate collections/cards, display matching collection counts or matching card count and use distinct amber feedback. Confirm changed cards before saving. Add a square reset button to restore default browsing.
- Replace the Card View overflow with direct matching square bin and pencil buttons; keep the delete confirmation. Use vector sorting arrows. Remove the distinct sorting preview field-name prefix and show complete Notepad content when sorting by it. Collapse blank search on focus loss and enable Reset only for actual browsing overrides. Add UI regression tests.
- Suppress collection-name conflict warnings for unchanged names during template updates and standalone renames. Warn explicitly about newly matched archived collections without offering restoration; retain the normal final save confirmation.
- Write profile format v5, continue reading versions 1–4, preserve all validation of IDs and foreign references. Add regression tests for schema 6 migration, backups, duplicate warnings, archived matches and sorting.


## Field-system redesign — UI foundations

- Remove the Home title; keep the launcher label and overflow menu.
- Rename Secondary preview to Secondary field; use `-` for no selection. Rename Long text, Date and Period to Notepad, Date(s) and Period(s), with French equivalents.
- Separate the sort-direction control from the selector. Share Default/Reverse across fields in each collection, including fallback to Primary, and display the type-specific arrow. Direction and Random are matching 48 dp square buttons; Random uses a shuffle icon. Preserve persisted comparator directions, filters, missing-value exclusion and tie-breaking.
- Enlarge the direction arrow without changing its 48 dp button. Separate the sort-save lock from destructive-operation busy styling to prevent controls from flickering during preference writes.
- Add sort-direction unit tests and update Home, template and collection browser instrumentation tests, including a suspended sort-save regression. No database or backup changes. Number(s), Choice, Tags and other data-model changes remain for subsequent increments.

## Pre-release review 25

- Review the complete committed pre-release archive; retain the database schema and dependency versions.
- Cache the Unicode combining-mark search regex and skip unnecessary normalization of ASCII strings. Preserve existing search and sorting semantics.
- Exclude release signing credentials and build artifacts from Git. Record verification results and remaining device/release checks in `PRE_RELEASE_REVIEW.md`.

## Fading scroll edges 24

- Replace directional chevrons with passive 24 dp fading edges, only in directions with more content. Reveal the actual underlying surface using an isolated alpha mask. Remove the chevron gutter from dialogs.
- Retain scroll state, input focus and fixed bars. Update Android pixel regression tests for both themes. No schema or dependency changes; Android build and device validation pending.

## Scroll direction hints 23

- Add persistent passive up/down chevrons at the trailing edge of scrollable lists and forms. Each is visible only when more content is available in that direction. Reuse existing screen margins; reserve a narrow fixed gutter for selector dialogs without a margin.
- Use muted theme colours, preserve all scroll states and touch behavior, and avoid layout shifts when hints appear or disappear.
- Add Light/Dark Android rendering and scrolling regression tests. No schema or dependency changes; Android build and device validation pending.

## Unified date and period fields 22

- Merge Date/Dates and Period/Periods into two multi-entry types, leaving seven selectable types. New values start empty; the first date picker preselects the current year.
- Preserve all existing and archived values with Room migration 5 to 6, changing only plural field-type tags. Profile format v4 reads v1–v3.
- 37 standalone Kotlin methods / 356 assertions passed; SQLite migrations and bilingual resource checks passed. Android compile and device verification pending.

## Flexible periods 21

- Replace Year Period with Period and add Periods; independently selectable date precision for both endpoints. Validate calendar ranges, canonical lists and exact duplicates.
- Render each date or period on a separate line in Card View; preserve compact previews. Sort by earliest start date, then Primary.
- Preserve existing and archived year-period values via Room migration 4 to 5; backup format v3 reads v1/v2.
- 37 standalone Kotlin methods / 351 assertions passed; SQLite migrations 3-to-5 and 4-to-5 and bilingual resource checks passed. Android compile and device tests pending.

## Unified dates 20

- Replace Year, Month Year and Years in the type picker with Date and Dates. Optional month/day precision, chronological lists, valid days and duplicate protection. Year Period remains unchanged.
- Preserve IDs, values and archives with a content-only Room migration (3 to 4). Version 2 profile backups remain able to import version 1.
- Display Rating List at the upper left of Home.
- 34 standalone Kotlin test methods / 303 assertions passed. Android compile and device tests pending; full repository stub check timed out.

## Profile backup 19 (2026-12-18)

- Move Secondary preview directly below Collection name, before the Primary field; retain scrolling and focus/reordering offsets.
- Implement versioned JSON profile export/import using the system file picker and platform JSON API. Include all active and archived data, typed values, stable IDs, scales, creation order, sorting, secondary preview and preferences.
- Validate before destructive replacement; show counts and offer a current-profile backup. Replace all data transactionally (no merge); optionally restore language and theme.
- Add isolated profile round-trip and invalid-import Android tests, DataStore restoration and template layout regression tests. Standalone Kotlin tests passed (30 methods, 243 assertions); actual Android compile, JSON implementation and on-device tests pending. No new dependencies or database migrations.

## Unreleased — Browsing refinements 18

- Immediate sort selection and direction changes; hide cards with missing sort values; individual Status filters persisted in schema 3.
- Search expands and focuses from a magnifier left of Sort, collapses and clears on a second tap; preserve expanded state on navigation.
- Red permanent-delete buttons for collections and fields; labels above Card View panels; only the Primary field keeps its template header label.
- Non-destructive 2-to-3 migration adds only nullable `sortStatus`.

## Unreleased — Collection browsing 17

- Enable live case/accent-insensitive Primary-field search with clear and count; Random selects uniformly from matches.
- Sort by any active sortable field, persist direction, compare typed values and put missing values last. Use the Primary field as the ascending tie-breaker, including first-year ties. Show distinct selected sort values in previews.
- Keep query and lazy-list state in the collection navigation destination; reset scroll on explicit search/sort changes.
- Lock entire rating scales while used; open read-only scale dialogs. Capitalize localized month names; clarify field removal counts. Try original pre-bronze colors for Card View only. Exact Figma fill verification blocked by tool rate limit.
- 26 standalone Kotlin tests, 210 assertions passed. New UI and Room tests included; Android build and device checks pending. No new dependencies or database migrations.

## Unreleased — Card view and field refinements 16

- Present each Card View field on a rounded content panel and centre the field stack in the available content area when it fits.
- Add optional Month Year with localized month labels and canonical ISO year-month storage. No schema migration.
- Prefill new-card Year Period endpoints with the current year; save untouched defaults and leave existing absent values unchanged.
- Prevent removal of rating options that are used by cards, in both the editor and transactional repository. Unused options remain removable; at least one option remains.
- Show field name and value count on separate lines in the removal dialog, with a preservation warning only for a nonzero count.
- Standalone Kotlin checks: 20 test methods, 188 assertions. Android build and device checks pending.

## Unreleased — Cards and collection creation order 15

- Order collections by original creation sequence, including restored collections. Version 2 migration adds a stable creationOrder column and initializes legacy rows from SQLite row IDs. No destructive fallback.
- Enable Add Card, full Card View, Edit and confirmed permanent Delete, with all eight field types, optional values and ID-based rating selection.
- Display secondary preview values; stage edits, show live duplicate Primary feedback and delayed empty validation, and preserve archived values.
- Add isolated Room ordering/migration tests and card value tests. Standalone domain checks: 19 methods, 161 assertions; repository type-checked against Room API stubs; SQLite migration SQL verified locally. Full Android compilation, instrumentation, keyboard and layout verification pending.
- No dependency changes. Full sorting, search, random and backup remain pending.

## Unreleased — Dialog contrast and year sorting rule 14

- Use dark brown text for enabled Light Mode dialog actions, including rating-scale reset, cancel, confirm and restore. Preserve Dark Mode yellow actions and explicit destructive colors. Use a shared dialog button component.
- Specify that Year, Years and Year Period sort by the first year only, then the Primary field alphabetically, independently of its display label. Missing values remain last. Full collection sorting is pending.
- No database or dependency changes. Device validation pending.

## Unreleased — Template and rating interaction refinements 13

- Toggle Sortable directly between Yes and No; keep the primary field locked.
- Use one row-based rating-scale editor for new and existing fields. Add Rating transfers focus to its new label without explicitly restarting the keyboard; moving a rating anchors its row at its prior viewport offset when the list can scroll that far. New scales retain a reset-to-default action; existing scales preserve option IDs and used-rating replacement choices.
- Ask for confirmation before committing a changed existing template; unchanged or reverted drafts close without a write. Include recovered field names in this single final confirmation and remove the redundant staging notice from the archived-fields list.
- Add Compose regression tests for direct toggles, save/cancel/no-op confirmation, recovery, new rating labels, real-touch focus transfer and scroll anchoring. No schema or dependency changes. Device validation pending.

## Unreleased — Default Rating and independent Years 12

- New collection drafts include a localized, editable Rating field (sortable, default scale) selected as the secondary preview. Existing templates and archived recovery are unchanged.
- Add Years (`YEARS`) alongside Year and Year Period. Canonical unique chronological lists use the existing typed value storage; no migration or dependencies. The multi-year card editor is planned with other value editors.
- Update domain, repository and UI regression tests for the new default and year type. Standalone domain tests: 16 methods, 124 assertions passed. The repository type-check attempt timed out; Android compilation and instrumentation tests remain pending.

## Unreleased — Existing template editing 11

- Enable Edit template and Rename collection in the collection menu. Reuse the validated creation editor and keep all template operations staged until Confirm.
- Lock saved field types and primary position; preserve stable IDs and values through renames and reordering.
- Add field removal choices with nonempty-card counts, confirmation for permanent deletion, staged archive browsing, and blue archived-name recovery for new fields. Reject renames that would merge two stored objects.
- Preserve rating option identities during rename/reorder; removing a used option explicitly replaces or clears its values. Rating changes remain staged, and recovered scales are locked until save.
- Add transactional stale-snapshot checks, safe name swaps, reference repair and isolated Room integration tests. No dependencies or schema changes.
- Local checks: 14 pure-domain test methods (97 assertions) passed with a standalone assertion harness; repository and DAO type-checked with Room API stubs. EN/FR resource names and format placeholders verified. Actual Android build and Room/Compose tests pending.

## Unreleased — New-field focus transfer 10

- Treat Add Field as a focus-transfer action rather than an outside tap. Do not explicitly hide the IME or request a duplicate show when focusing the new row.
- Restart keyboard-dismiss observation after deliberate transfers and ignore brief hidden/visible IME transitions. Preserve actual Back dismissal and tap-away validation.
- Add real-touch regression tests for repeated Add Field presses and validation of the previous empty input. No schema or dependency changes; device testing pending.

## Unreleased — Live duplicate feedback and editor exit 09

- Restore immediate, focus-independent duplicate-name feedback for collections and fields; keep required-empty feedback deferred until blur or attempted confirmation. Preserve blue archived-name recovery.
- Suppress validation during save, discard confirmation and the departing editor animation to avoid transient false errors, including the saved collection matching its own name.
- Clear retained text focus when a visible software keyboard is dismissed, and avoid navigating away on the first Back while the keyboard is open.
- Add domain and UI regression coverage. No schema or dependency changes; actual keyboard and animation behavior requires device testing.

## Unreleased — Primary field lock and reorder anchoring 08

- Fix the Primary field in first position, remove its move/delete controls, and disable Up on the first optional field. Enforce the rule in the creation draft and repository, and normalize older restored drafts. Do not rewrite stored collections.
- Anchor reordered fields at their previous viewport offset whenever the list can scroll that far; preserve stable IDs and preview selections.
- Update domain, Room and Compose regression tests. No schema or dependency changes; device testing pending.

## Unreleased — Keyboard-aware field visibility 07

- Treat the field name, validation feedback, Type and Sortable selectors as one scroll relocation target. Re-evaluate the target when the available list viewport or group height changes, including keyboard resizing. Do not follow manual scroll offsets; preserve native input relocation when the whole group cannot fit.
- Add an instrumentation regression test for focused control-group bounds after adding several fields. No database or dependency changes. Device validation pending.

## Unreleased — Focus and validation refinements 06

- Focus Collection name automatically when opening creation. Keep newly added field names neutral while editing.
- Check required and duplicate names on blur or Confirm; show both conflicting field names after editing. An unchecked error permits a confirmation attempt, but cannot save invalid data; once all errors are shown, Confirm is disabled until fixed.
- Dismiss text focus/keyboard on completed outside taps, not on scrolling or text-to-text taps. Clear focus before opening selectors and the rating-scale dialog so dismissing them does not reopen the keyboard.
- Add reusable tap-away focus handling and domain/UI regression tests. No schema or dependency changes. Device validation pending.

## Unreleased — Collection interface refinements 05 (2026-12-18)

- Focus and scroll to new field name inputs; use muted italic placeholder text.
- Present creation screens from below, collection browsing from the right, and reverse these motions on Back (260 ms).
- Show missing field names and a persistent reason above disabled Confirm.
- Provide explicit Restore and Delete permanently actions for archived collections, with confirmation and a transactional archived-only deletion guard.
- Add isolated Room regression coverage for archived deletion, cascading data removal and name reuse. No schema or dependency changes. Device validation pending.

## Unreleased — Navigation and collection creation 04 (2026-12-18)

- Add Navigation Compose 2.9.7 and routes for Home, new collection, Collection and Archives. Creation/restoration replaces its temporary route.
- Add the staged collection creation editor with all seven field types, locked primary Text/sortable field, optional secondary preview field, reorder controls and custom rating labels.
- Validate active duplicates in red; archived collection names use blue and require confirmation to restore the original template instead of replacing it. Confirm saves the complete template and preview choice in one Room transaction. Back/Cancel warns only about changed drafts.
- Enable collection archive, archive-list restoration, name-based restoration and two-step permanent deletion. Existing template editing/rename, card editing, search, sort and random remain disabled.
- Add English/French resources and tests for draft validation, state restoration, preview references and collection restoration. 24 standalone Kotlin checks passed; Android build and updated instrumentation tests pending.
- Preserve schema v1 and the approved colour palette. Reordering currently uses up/down buttons, rating labels use a one-per-line editor, and the final Figma visual comparison remains pending.

## Database 03 (2026-12-18)

- Add Room 2.8.5, KSP 2.3.16 and schema export, without changing the existing AGP/Kotlin/SDK baseline.
- Define the five-table dynamic schema with stable UUIDs, normalized unique names, precise decimals, composite foreign keys and cascading deletion.
- Add transactional repository operations for initial creation, card edits, archival/recovery, sorting/preview references and deletion; staged template modifications remain pending.
- Load real collection summaries on Home; retain empty state and pending editor/backup dialogs.
- Add pure domain checks and isolated in-memory Room instrumentation tests. User confirmed Android build and all three original database instrumentation tests passed.

## Preferences and Home 02 (2026-12-18)

- Open an empty Home screen with fixed bars, centered collection tiles when supplied, conditional Archives and a standard Add Collection button.
- Move theme, EN/FR and Import/Export actions into the three-dot menu with monochrome icons.
- Add Preferences DataStore 1.1.7; persist theme and language independently, with English/system theme as initial defaults.
- Localize all currently defined Compose strings and card-count plurals in English and French without translating collection names.
- Add explicit pending dialogs for collection creation and profile backup; no fake collections or destructive actions.
- Add language unit tests, isolated persistence instrumentation test and Home menu UI test; automated test execution has not been confirmed. User confirmed the update works on-device.
- Preserve the approved palette and build baseline; add only the DataStore dependency.

## Foundation 01 (2026-12-18)

- Document the agreed functional specifications, proposed architecture, database plan, colour palette and roadmap.
- Replace generated Material theme colours with the approved light and dark palettes; disable wallpaper-driven dynamic colours.
- Add reusable card surface and standard/primary button primitives.
- Add a temporary interactive theme preview and colour contrast tests.
- Preserve the generated Gradle configuration, application ID and minimum SDK.
- Android build and on-device Light/Dark preview verified by the user; automated test execution not confirmed.

## Initial project

- Generated Kotlin/Compose project, initial build and run on physical device confirmed by user.
- Initial GitHub repository configured.
