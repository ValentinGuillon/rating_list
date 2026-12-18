# Changelog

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
