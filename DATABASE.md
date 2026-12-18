# Database — version 1

Room 2.8.5 with KSP 2.3.16. SQLite file: `rating_list.db`. Schema export is configured in `app/schemas/`; commit the generated JSON files after the first successful build. Do not manually edit them. No destructive migration fallback is enabled.

## Tables

| Table | Contents and constraints |
|---|---|
| `collections` | UUID, name, normalized unique name, archive flag, selected sort field/direction and secondary preview field |
| `fields` | UUID, collection ID, name/key, type, position, sortable/primary/archive flags; unique collection/name pair |
| `cards` | UUID, collection ID, required Name and normalized key; unique collection/name pair |
| `field_values` | Unique card/field pair, collection ID, nullable typed columns. Composite foreign keys enforce common collection ownership and rating option ownership. |
| `rating_options` | UUID, Rating field ID, option label/key, position; unique field/label pair |

A template is represented by its collection's fields. Name is stored only in `cards`, not duplicated in `field_values`. The primary field definition is retained and its label is independent of card names. From increment 08, new templates must have the primary field at position zero; older saved templates are not silently rewritten. Existing-template editing and backup import must enforce the same rule when implemented. UUIDs are generated when confirmed writes execute. Name keys trim, normalize to Unicode NFC and lowercase using Locale.ROOT; accents remain distinct. This is locale-independent lowercasing, not exhaustive Unicode case folding. Rating labels use the same normalized uniqueness rule. All field and status types use stable enum names (not ordinals).

## Typed values

| Type | Stored representation |
|---|---|
| Text / Long Text | textValue (single-line constraint for Text) |
| Number | numberValue: canonical decimal string from BigDecimal; no floating-point rounding; sort numerically after decoding |
| Year | firstYear: integer |
| Year Period | firstYear and latestYear: integers, latest >= first |
| Rating | ratingOptionId: stable option UUID from the same field |
| Status | statusValue: CANCELED, COMPLETED, ONGOING |

Absent optional values have no row. A null edit clears a value; omitted keys remain unchanged. Blank text is absence. A Year or Year Period uses years 1–9999 as the initial implementation choice; a nonempty period requires both endpoints. These choices may be revisited before the field editors are built. Rating labels are stored high-to-low in position order; option identities survive later edits. Default rating scale: S, A+, A, A-, B+, B, B-, C+, C, C-, D+, D, D-, E+, E, E-.

## Persistence boundary

`CollectionRepository` is the intended write interface. Room enforces unique name keys, references, and cascading deletes. The repository enforces valid field types, exactly one primary sortable Text field at position zero at creation, required card names, typed values, valid rating option ownership, no writes to archived content and valid sorting/preview references. UI must not write directly through the DAO. Validation and writes execute in the same transaction. The schema alone does not enforce the primary-role/type invariant or valid sort/preview references; repository methods and future import validation must preserve them.

Implemented: atomic initial collection/template creation, snapshot reads, observable collection summaries with counts, atomic card creation/update, explicit collection/field archive and recovery, value counts, collection sort/preview preferences, and permanent deletion of collections, optional fields and cards. Archiving preserves rows; permanent deletion cascades to associated values and rating options. Removing a selected field resets sorting to ascending Name and clears secondary preview if it referred to that field. Restoring it does not overwrite the current settings. Primary Name cannot be archived/deleted.

Still pending: full staged template edits (including renaming, reordering, adding fields, archived duplicates, sortable changes and editing rating scales), the existing-template editor, card editor, sorting/search, profile backup validation and restore. The repository does not yet expose those editing workflows. No demo records are inserted. Home reads the actual database. Increment 04 implements staged creation with atomic secondary preview selection and collection archive/recovery/deletion, without changing schema v1. The repository validates the secondary-field index and excludes the primary field.

## Backup and migration

Keep database migrations explicit and versioned. Profile backup will be a separate versioned portable JSON format, including stable relationships, archives, rating options, sorting/preview settings and global preferences. Import validates complete data and invariants before a confirmed transaction. Format and conflict policy remain pending. Generated database files and personal backup files must never be committed.

## Verification

Pure Kotlin normalization/decimal checks were executed outside Android. Instrumentation tests use a separate in-memory database to exercise constraints, rollback, archive/restore and cascading deletion. The user confirmed the initial three instrumentation tests passed on-device. Increment 04 adds a new test covering preview selection and collection restoration; the updated suite and Android build still require device verification.
