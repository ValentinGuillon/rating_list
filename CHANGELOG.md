# Changelog

## Unreleased — Database 03 (2026-12-18)

- Add Room 2.8.5, KSP 2.3.16 and schema export, without changing the existing AGP/Kotlin/SDK baseline.
- Define the five-table dynamic schema with stable UUIDs, normalized unique names, precise decimals, composite foreign keys and cascading deletion.
- Add transactional repository operations for initial creation, card edits, archival/recovery, sorting/preview references and deletion; staged template modifications remain pending.
- Load real collection summaries on Home; retain empty state and pending editor/backup dialogs.
- Add pure domain checks and isolated in-memory Room instrumentation tests. Android build, schema generation and device tests are pending.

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
