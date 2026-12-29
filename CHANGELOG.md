# Changelog

## Redesign 14 R39 — Initial card focus after navigation

- The R38 device regression run passed 303 of 304 instrumentation tests, with build, JVM tests and lint successful. The sole failure was initial Primary text focus in `NormalNavigationTest`. Delay new-card/quick-text autofocus until the navigation entry resumes; verify focus with bounded frame retries and respect manual focus/dismissal. Preserve creation, editing, validation, and committed-save navigation behavior. Keep the end-to-end autofocus assertion and add deferred-focus/no-stealing regressions. Root cause is a likely focus timing race; Android retest is required. No schema or profile changes.

## Redesign 14 R38 — Contact before backups

- Swap Contact and Import / Export in the Home overflow menu. Update the English and French visual-order regression assertions. No other behavior changes.

## Redesign 14 R37 — Home menu order

- Order the Home overflow actions as theme, language, time format, Introduction, Import / Export and Contact. Preserve labels, icons, settings and actions. Add English and French visual-order regression assertions. No database or profile changes.

## Redesign 14 R36 — Large backup limits

- Replace the 2 GiB aggregate backup ceiling with a shared 32 GiB expanded-content budget and a separate 32 GiB + 256 MiB ZIP-wire budget. Keep the 32 MiB JSON, 64 MiB per-image, 100 million pixel and 100,000 unique-image guards. Use overflow-safe Long accounting and consistent image/entry limits. Preflight cloud snapshot sizes, index remote blobs by name, and show localized size-limit failures without recording a successful receipt. No Room or portable format change. Large real-device transfers remain unverified.

## Redesign 14 R35 — Repository links

- Add a direct link to the latest published GitHub release in README and reference the repository-local [Figma design file](design/RatingList.fig) in project documentation instead of the original shared design URL. Documentation only; no application or database changes.

## Redesign 14 R21 — Profile identity and backup protection

- Add atomic content revisions and independent profile/state/backup UUIDs, backup creation timestamp and canonical content fingerprint. Show amber Home warning when current content needs backup. Exclude browsing preferences, display preferences and device activation from dirty tracking.
- Capture after destination selection, protect referenced images during export, record success only after stream close and an exact-head check. Require a successful protective export before replacing nonempty data; preserve intact restored lineage and flag edited imported content.
- Advance Room to 15 and portable profile to 19. Preserve previous schemas; Android build generates schema 15. Retain all fixture data and provide optional non-destructive format-18 conversion. Google Drive not yet implemented. Android verification pending.

## Redesign 14 R5 — Relative Date sorting

- Add Future and Past options for Date(s). Default compares the closest qualifying occurrence first; Reverse reverses the distance ordering without changing the chosen occurrence. Ordinary chronological strategies keep their established precision groups.
- Interpret missing finer components as the whole specified civil-time interval and missing coarser components as recurrence. Use exact Gregorian arithmetic, including leap-day skips, short months, BC and arbitrary years. Current intervals qualify for both strategies.
- Mute cards without a qualifying occurrence, keep them clickable and outside Random, count eligible cards independently of search, and retain every saved entry in the previews and frozen navigation order. Persist both strategies using the existing canonical sort token. No schema or fixture changes. Android verification pending.

## Redesign 14 R4 — Focus and active detail controls

- Keep Delete and Edit enabled and visually unchanged while detail pages slide; actions target the newly selected card, and actual saves/deletions still guard against concurrent operations.
- Move the caret to the end every time an input gains focus across outlined and compact inputs, without resetting selection while editing or changing stored data on focus alone. Retain the existing layout, IME options and validation. Add regression coverage; Android validation pending.

## Redesign 14 R3 — Quick text cursor

- Place the initial cursor at the end of Text and Notepad content in quick editing, preserving subsequent selection and cursor movement. The full editor, validation, storage and profile are unchanged. Add focused instrumentation regressions. Android validation pending.

## Redesign 14 R2 — Detail interactions

- Recognize moderately diagonal horizontal swipes before vertical scrolling consumes them; keep deliberate vertical scrolling and require a completed horizontal displacement. Slide outgoing and incoming card pages together under the fixed top bar, retaining same-card scroll on refresh and resetting each new page.
- Replace long-press quick field editing with double-tap only; expose the equivalent custom accessibility action. Quick Choice directly presents its staged selection in the animated edit screen.
- Highlight only the effective ordinary sorting field with a thicker yellow value-panel border, even when empty. Added highlights no field.
- Enter all editing destinations from the top, creation from below; reverse the corresponding motion on Back. No storage, profile, sorting or selection-mode changes. Android validation pending.

## Redesign 14 R1 — Core refinements

- Disable initially empty creation Confirm actions; retain archive recovery and switch archived-card Confirm/Delete order.
- Replace card creationOrder with nullable ISO-exported addedAt timestamps; Added defaults to latest first with localized preview dates. Extend ties to Primary, Secondary, latest Added and ID.
- Add atomic multi-card deletion with long press or overflow entry and a zero-inclusive counter.
- Freeze detail navigation IDs for horizontal swipes and choose a surviving neighbor after deletion. Add isolated long-press quick field editing while keeping the full pencil editor.
- Advance schema to 13 and portable profile to 16. Generate the actual Room schema from the Android build; reset debug only. Update the synthetic fixture and tests. Android validation pending. Remaining R14 groups are not implemented here.

## Field-system redesign 13 — Adaptive card previews

- Redesign 12 (field-type conversions) was cancelled before implementation; retain the existing type lock and manual field replacement workflow.
- Show complete Primary and Secondary values for every field type, using natural wrapping without ellipsis. Keep a short highlighted Secondary beside the Primary and move longer or multiline values to a full-width badge below the main text. Measure actual typography and available width.
- R2: supersede the representative-only preview from R1. Show all saved entries on separate lines for Primary, Secondary and additional sorting fields, preserving order, repetitions, number representation, date precision, Tags spelling and Duration units. Every Period includes both endpoints and its calculated duration/range in parentheses, including unavailable durations. The browser shares one clock between sorting and previews. Restore the original Redesign 11 sorting implementation; sorting does not change preview contents. Never duplicate a Primary or Secondary value.
- R3: keep longer/multiline Secondary values below the main text, but let the badge wrap its content, aligned to the right with centered text and bounded by the available card width. Preserve the inline layout for short single-line values.
- R4: left-align text inside every Secondary badge, retaining the R3 content width, right alignment and inline placement rules.
- Preserve sorting/search, Added, Random, muted interaction, card details, all stored values and the existing synthetic profile. Schema 12 and profile 15 are unchanged. Add complete-value and preview-layout regressions; remove the R1-only representative-projection tests for the superseded API. Approved and merged (PR #13, `cfda0ef`).
- Redesign 14 addresses separately agreed refinements and features.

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
- Lock entire rating scales while used; open read-only scale dialogs. Capitalize localized month names; clarify field removal counts. Try original pre-bronze colors for Card View only. Exact fill verification against the [Figma design](design/RatingList.fig) was blocked by the tool rate limit.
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
- Preserve schema v1 and the approved colour palette. Reordering currently uses up/down buttons, rating labels use a one-per-line editor, and the final visual comparison against the [Figma design](design/RatingList.fig) remains pending.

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

## Redesign 14 R6 — Image(s)

Added the ninth field type, multi-select photo picker, ordered image editing, first-image previews with additional count, detailed image panel, gallery swipe/pinch/pan, image presence sorting/search, shared content-addressed original storage, archive-safe reference collection and validated portable ZIP backups. Bumped profile format to 17 without changing Room schema 13. Added image fixture and regression tests; actual Android validation pending. R5 was approved.

## Redesign 14 R7 — Full-width viewing and entry reorder anchoring

Remove extra horizontal margins from detailed card panels and the gallery main image; retain safe system insets, panel interior padding, vertical spacing and aspect-fit rendering. Match the template editor when moving any of the six multi-entry types in full or quick editing: preserve the moved row's viewport position as far as scrolling permits. Use measured adjacent-row height and spacing, including unequal heights; for Image(s), spend the scroll distance in the bounded inner list first and pass any remaining movement to the outer editor. No schema, profile, image storage or fixture changes. Added layout, row-order and scroll-planning regressions.

## Redesign 14 R8 — Reorder regression test setup

Correct the instrumentation fixture to establish sufficient upward scroll capacity before asserting exact anchoring. Keep the 2 dp tolerance and saved-order assertions; add an explicit top-edge clamp regression. R7 production code, schema and profile are unchanged. Device retest required.

## Redesign 14 R9 — Blocked swipe cues and animated images

Add a short, accent-colored edge fade when a card or gallery swipe cannot navigate further. Preserve frozen card order, zoom/pan and existing transitions. Loop animated GIF and supported WebP main detail/gallery images using native drawable playback on API 28+ with a guarded older GIF fallback; keep previews, editor rows and thumbnails still. Stop hidden playback, retain originals, remove detailed-image tap ripple without removing single/double-tap actions. Added targeted regression tests and small animated fixtures. Room schema 13, profile format 17 and user image backup formats unchanged; actual Android validation pending.

## Redesign 14 R10 — Image tap regression synchronization

The R9 targeted device run passed five of six tests. The remaining test asserted a single-tap callback before the combined single/double-tap gesture had necessarily resolved. Await the actual touch callbacks with a bounded timeout and verify the exact action sequence, retaining static-thumbnail and real touch assertions. Test-only change; device retest required to confirm the suspected timing issue.

## Redesign 14 R11 — Swipe fade color

Use the current theme background rather than the yellow primary accent for blocked card and gallery swipe fades, matching the color revealed by vertical scroll fades. Timing, opacity, geometry and gesture behavior remain unchanged. No storage or profile changes.

## Redesign 14 R12 — Swipe fade field color

Use the themed detailed field panel color (`detailPanel`) for blocked card and gallery swipes instead of the R11 screen background, which had insufficient contrast in Light mode. Keep timing, opacity, geometry and gestures unchanged. No storage or profile changes.

## Redesign 14 R13 — Theme-specific swipe fade

Restore the R11 background color and 36 dp maximum depth in Dark mode. In Light mode, keep the field-panel color and increase the maximum depth from 36 dp to 112 dp. Both modes retain the one-third-width cap, 300 ms timing, opacity and existing gestures. No storage or profile changes.

## Redesign 14 R14 — Still GIF indicator

Label GIFs whenever displayed as a still bitmap. Apply a compact, noninteractive white GIF label on a translucent dark background at the upper-left of the shared image area, leaving the bottom-right additional-image count unchanged. Detect the format from the stored original signature, not its filename. Do not label other formats or successfully decoded animated drawables. Preserve animation, gestures, originals and backup formats. Extend the image UI regressions and add a single-frame GIF fixture.

## Redesign 14 R15 — Date(s) reminders (pending validation)

- Stable Date(s) occurrence UUIDs and optional portable reminder configuration, preserving original date values and duplicate identity. Room schema 14, profile format 18; historical schema 13 retained.
- Home bell and shared Upcoming/Inactive segmented selector; Period Start/End shares the contiguous split control.
- One-time/recurring reminders with configurable missing finer components and elapsed offsets, explicit device activation after import, archive suspension and deletion cleanup.
- Group simultaneous notifications across collections and open a frozen cross-collection card session without altering ordinary browsing.
- Add reminder domain, Room and UI regression tests and extend synthetic profile fixtures. Android build, KSP export and delivery checks remain required.

## Redesign 14 R16 — Active reminder bells and detail context

- Use a filled bell for reminders with a valid scheduled activation on this device; outline configured inactive reminders and omit the entry indicator when unconfigured. Date dialog action stays available with an outline before configuration. No premature active indicator for unsaved drafts. Home navigation and notification icon stay unchanged.
- Opening from Reminders highlights the concerned Date(s) fields using the existing detail border, initially positioning the list at the first visible target in template order. The tapped time group selects the opened card's fields; other cards in the frozen reminder session use their relevant visible-tab fields. Notification sessions use their batch fields. Keep normal collection sort highlighting, same-card scroll retention and cross-collection swipe behavior. Archived fields remain hidden in Card View.
- UI-only refinement: no Room, profile, alarm delivery or permission changes. User reported R15 notifications work; R16 Android verification still required.

## Redesign 14 R17 — Home refinements

- Stage collection reordering from a long press on Home, with Return/check actions and scroll anchoring. Persist the selected active order atomically using the existing order slots; creation and restoration append, and portable backups preserve the order.
- Fill the Home bell only when a reminder is actually scheduled. Open Home Reminders from the left and Archives from below, reversing on Back. No schema or profile version change. Android validation pending.

## Redesign 14 R18 — Home reorder scroll anchoring

- R17 device validation: 9 of 10 tests passed; the first-visible collection reorder test failed its unchanged 2 dp scroll-position assertion. Request the moved row's new index only after the reordered item provider has been committed, preserving the measured row offset and normal boundary clamping. Extend coverage for first-visible and middle rows and the top boundary. No persistence, notification, schema or profile changes. Device retest pending.

### Redesign 14 R19 — Direct Date(s) reminder configuration

- Replace the nested Date entry reminder editor with one right-aligned square bell per saved Date(s) occurrence in Card View. Distinguish active (filled), inactive (crossed outline) and unconfigured (original outline). Remove reminder controls from full/quick card editors. Preserve date text double-tap quick editing.
- Confirm/remove writes only the selected occurrence in a guarded Room transaction; Cancel changes nothing. Date editor saves retain stable IDs, preserve the latest reminder configuration and recalculate it if the date changes, without automatically activating imported reminders.
- Preserve the existing runtime, Home bell, grouped notification navigation, highlighting, R18 collection reorder and portable format. Schema 14 / profile 18 unchanged. Add targeted indicator, repository and UI regressions.

### Redesign 14 R20 - Reminder icon mapping

- Keep the filled bell for active reminders. Use the plain outline for configured inactive reminders and the crossed outline for dates without a configured reminder. Keep the date-row layout, Home bell, scheduling, labels and storage unchanged. Update the indicator regression and current documentation.

### Redesign 14 R22 - Home reorder return icon

- Replace the text Return action with the existing back-arrow vector in the standard 48 dp top-left icon button. Preserve the localized accessibility description, disabled state, discard confirmation and all reorder behavior. Update Home UI tests to interact with the icon rather than text. Backup status, schema 15 and profile format 19 are unchanged.

### Redesign 14 R23 — optional Google Drive backups

- Add account authorization, device-local link settings, persistent automatic backup work and manual Back up now.
- Immutable format-19 cloud history, SHA-256 original image reuse, conservative five-version retention and protected branch tips.
- Extend Import / Export with Google Drive controls and explicit validated restore; preserve manual backup safety and imported reminder activation.
- Schema 15 / profile 19 unchanged. Live OAuth/Drive device validation pending.


### Redesign 14 R24 — first-launch language selection

- Bilingual first-launch screen with direct English/French choices; reuse the persisted language key to distinguish explicit selection from fallback English.
- Preserve existing and restored selections, theme/clock, normal Home language toggle, portable preferences and content revision semantics.
- Handle preference read/write errors without assuming a successful choice; add isolated preference and Compose startup regression tests.
- Room schema 15 and profile format 19 unchanged. Device validation pending.

### Redesign 14 R25 - Contact

- Add Contact to the existing Home overflow with a localized dialog and underlined public email action.
- Use recipient-only ACTION_SENDTO mailto intent, handle unavailable clients, never send or attach data automatically. The single non-translatable support address resource remains empty until the actual dedicated address is confirmed.
- Preserve schema 15/profile 19, reminders, backups and existing Home controls. Device validation and final support address configuration pending.

### Redesign 14 R26 — Contact address

- Configure the dedicated public support address `ratinglist.app@gmail.com` and verify its presence in both Home Contact languages in the instrumentation regression. No other runtime code or storage changes. Device validation pending.


### Redesign 14 R27 — interactive tutorials

- Offer the introduction on Home after language selection; follow existing collection/template/card navigation, with no unsolicited data creation.
- Add 17 localized contextual and replayable lessons (collection order, template, sorting/search, Advanced search, card editing/detail, Date(s), Period(s), Duration(s), images/gallery, reminder setup/list, archives, backups and Contact, plus introduction).
- Add Home Tutorials menu, individual Skip/Done and persistent global automatic-tutorial switch. Explicit replay remains independent. Save in-progress UI session across recreation. Store completion/opt-out only in local DataStore; preserve existing portable preferences and data revision semantics.
- Existing confirmation, gesture, backup and reminder behavior stays authoritative. No new dependencies, Room schema or profile version. Standalone policy/controller checks use compatibility shims; Android validation pending.

### Redesign 14 R28 — first-launch theme and restrictive introduction

- Save an explicit light/dark theme during startup after language selection; keep independent local setup state and preserve existing portable settings.
- Replace Start/Next-based coaching with the user's action-driven introduction, default template, real Confirm saves, pencil, quiet edit and completion after returning to Card View. Disable unrelated controls and automatic focus during guided editing; preserve validity and safeguards. Keep explicit Skip/Disable and independent replay.
- Suspend the unapproved R27 generic advanced/contextual coaching while individual restrictive sequences are designed. Restore underlying contextual screens to their exact R26 bytes; retain topic IDs and draft text.
- Add isolated startup/theme persistence, action-order and full navigation UI regressions. No Room/profile schema changes; Android validation pending.

### Redesign 14 R29 — introduction selector regression correction

- R28 device report: 11 of 13 targeted tests passed. Both full introduction flows stopped at the same Primary selector disabled-state assertion. The selector tag identifies the outer layout Box, while its nested RatingListButton already receives the restrictive enabled flag. Assert the real clickable descendant for both Primary and Secondary selectors, matching the established template-test pattern; retain the disabled-state requirements and all remaining flow assertions. No production, resource, storage or dependency changes. Device retest pending.

### Redesign 14 R30 — introduction card-save retest synchronization

- R29 device report: both flows progressed beyond the role-selector assertions and timed out waiting for Card View after confirming the first card. The exact cause is not yet established. Reuse the existing card-editor test pattern of waiting for stable real IME insets and visible button bounds, then clicking once. No production behavior changed.
- Check the entered text and persisted first card independently of completion; report isolated database counts and all Compose roots on a stage timeout, distinguishing a missed action, save failure, unexpected dialog or navigation problem. Keep all original flow/restriction/persistence assertions. Android retest required.

### Redesign 14 R31 — separate editor commits from navigation

- R30 real-device diagnostics show both introduction tests committed exactly one collection but remained on the template screen with a generic save error. The old editor catch covered both the write and the post-save navigation callback, so it could misreport a successful commit as a failed save and permit a duplicate retry. The original exception was swallowed; its exact class/cause cannot be recovered from the supplied report.
- Collection/template and card editors now retain successful commit results in saveable state, immediately lock repeat mutations, and complete navigation separately after composition, on Android's main dispatcher. A failed navigation displays a distinct localized saved-successfully dialog; retry opens the destination using the same result, without repeating the write. A nullable card result still represents successful deletion. Actual database failures keep the existing retryable error. UI-thread dispatch is defensive and a candidate correction for the intermittent post-save navigation failure; real-device validation is still required.
- Log caught save and navigation exceptions separately under `RatingListEditor`, and include the process's filtered log in the full-flow tutorial failure diagnostics. Add explicit post-commit failure/retry tests in both editors, with single-write and main-thread callback assertions. No tutorial restrictions, database schema, profile format, reminders or cloud logic changed. Android test execution pending.

### Redesign 14 R32 — remove tutorials

At the user’s request, cancel and remove all introduction/contextual tutorial functionality, menu/replay, resources, state, tests, and action/focus restrictions. Restore normal R26 navigation and interactions, keep R28 first-launch language and color-theme selection, and retain the independent R31 post-commit navigation safeguard and its regressions. Replace the tutorial navigation tests with ordinary creation/editing navigation coverage. No schema/profile change or backup limit change.

### Redesign 14 R33 — welcome and advanced interactions

- Add a short localized informational welcome after the persisted language and theme choices. Explain customizable collections, images/animated GIFs and date reminders; optional Advanced options explains four existing gestures. Done is the only exit; the dedicated page contains no unrelated app actions and ignores Back.
- Persist only the one-time device-local welcome acknowledgment. Await a successful write/read, handle read/write failures and preserve normal navigation after an acknowledged session. Existing installations without this key see the welcome once; portable preference restore never changes the acknowledgment.
- Home's Introduction item, after Contact, replays both pages without changing local acknowledgment or profile content. Normal Home state, editors, autofocus, navigation and gestures are otherwise unchanged. Add preference and UI regressions; no schema, profile, dependency or backup-limit changes. Android validation pending.
