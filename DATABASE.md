# Database — version 7

Room 2.8.5 with KSP 2.3.16. SQLite file: `rating_list.db`. Schema export is configured in `app/schemas/`; commit the generated JSON files after the first successful build. Do not manually edit them. No destructive migration fallback is enabled.

## Tables

| Table | Contents and constraints |
|---|---|
| `collections` | UUID, name, normalized name lookup key (non-unique), archive flag, selected sort field/direction, secondary preview field and stable creation order |
| `fields` | UUID, collection ID, name/key, type, position, sortable/primary/archive flags; non-unique collection/name lookup index |
| `cards` | UUID, collection ID, required Name and normalized key; non-unique collection/name lookup index |
| `field_values` | Unique card/field pair, collection ID, nullable typed columns. Composite foreign keys enforce common collection ownership and rating option ownership. |
| `rating_options` | UUID, Rating field ID, option label/key, position; unique field/label pair |

A template is represented by its collection's fields. Name is stored only in `cards`, not duplicated in `field_values`. The primary field definition is retained and its label is independent of card names. From increment 08, new templates must have the primary field at position zero; older saved templates are not silently rewritten. Existing-template editing keeps the Primary field first; backup import preserves historical positions in older saved templates without silently rewriting them. UUIDs are generated when confirmed writes execute. Name keys trim, normalize to Unicode NFC and lowercase using Locale.ROOT; accents remain distinct. This is locale-independent lowercasing, not exhaustive Unicode case folding. Rating labels use the same normalized uniqueness rule. All field and status types use stable enum names (not ordinals).

## Typed values

| Type | Stored representation |
|---|---|
| Text / Long Text | textValue (single-line constraint for Text) |
| Number | numberValue: canonical decimal string from BigDecimal; no floating-point rounding; sort numerically after decoding |
| Date | textValue: comma-separated distinct chronological date encodings, e.g. `2001,2004-04,2010-02-28`. Missing components retain their precision. One date is a one-element list. Empty list clears the value. |
| Period | textValue: comma-separated distinct ranges ordered by start then end, with endpoints separated by a colon, e.g. `2001:2004,2024-02-29:2025-03`. A single range is a one-element list. Empty list clears the value. |
| Rating | ratingOptionId: stable option UUID from the same field |
| Status | statusValue: CANCELED, COMPLETED, ONGOING |

Absent optional values have no row. A null edit clears a value; omitted keys remain unchanged. Blank text is absence. Date and Period use years 1–9999; a nonempty period requires both endpoints. The earliest possible start must not be after the latest possible end; precision remains unchanged. New-card Date and Period drafts begin empty. Existing absent values remain absent. Rating labels are stored high-to-low in position order; option identities survive later edits. Default rating scale: S, A+, A, A-, B+, B, B-, C+, C, C-, D+, D, D-, E+, E, E-.

## Persistence boundary

`CollectionRepository` is the intended write interface. Room enforces stable unique IDs, unique rating labels within a field, references, and cascading deletes. Collection, field and card names are non-unique labels. The repository enforces valid field types, exactly one primary sortable Text field at position zero at creation, required card names, typed values, valid rating option ownership, no writes to archived content and valid sorting/preview references. UI must not write directly through the DAO. Validation and writes execute in the same transaction. The schema alone does not enforce the primary-role/type invariant or valid sort/preview references; repository methods and import validation preserve them.

Implemented: atomic initial collection/template creation, snapshot reads, observable collection summaries with counts, atomic card creation/update, explicit collection/field archive and recovery, value counts, collection sort/preview preferences, and permanent deletion of collections, optional fields and cards. Archiving preserves rows; permanent deletion cascades to associated values and rating options. Removing a selected field resets sorting to ascending Name and clears secondary preview if it referred to that field. Restoring it does not overwrite the current settings. Primary Name cannot be archived/deleted.

Increment 11 implements atomic staged template edits: collection/field renaming, field reordering, new fields, archive/restore/deletion, sortable and preview changes, and ID-preserving rating scale changes. An edit uses a frozen collection snapshot and checks for stale data inside its save transaction. Temporary unique keys allow rating option label swaps; field-name swaps no longer require them. as of increment 17, an entire scale becomes immutable while any card references an option in it. Draft validation and transaction-level usage checks enforce this; an unused scale remains editable. Sorting settings are persisted by an independent transaction without changing secondary preview settings. An archived name match offers Restore or Ignore. Restoration explicitly selects a stored field ID and its type and rating scale; Ignore creates an independent field. Names do not reserve identities. If the selected sort field is unavailable or no longer sortable, sorting returns to Primary and preserves Default/Reverse mode.

Card editor UI is implemented in increment 15; sorting/search/random in 17–18. Profile backup validation and restore are implemented in increment 19. No demo records are inserted. Home reads the actual database.

## Backup and migration

Version 2 adds `collections.creationOrder` (non-null integer, default 0). The explicit 1-to-2 migration adds the column and backfills existing rows from their SQLite row IDs; version 1 did not store creation timestamps, so insertion order of surviving rows is the best available historical order. New collections are assigned MAX(creationOrder)+1 in the creation transaction, including archived rows in the maximum. All subsequent operations preserve this number; restoration does not reinsert the collection. Export/import must preserve creation order. The migration leaves every existing row and foreign key intact. Version 3 adds nullable `collections.sortStatus` (TEXT) with an explicit 2-to-3 migration. Existing sorts remain unchanged with a NULL filter. A non-null filter is valid only for a selected active sortable Status field; selecting another field or losing that field clears the filter. Export/import must preserve it. Version 4 is a content-only 3-to-4 migration: YEAR values move from firstYear to textValue and YEAR/MONTH_YEAR definitions become DATE, while YEARS becomes DATES without changing its existing payload. Active and archived fields are included. IDs, collection order, sorting, previews and Year Period remain unchanged. Version 5 is a content-only 4-to-5 migration: YEAR_PERIOD becomes PERIOD and its two integer years are encoded as `first:latest` in textValue; the old integer payload columns are cleared. Archived fields and all stable IDs are preserved. No table is dropped or column added. Version 6 is a content-only 5-to-6 migration: DATES becomes DATE and PERIODS becomes PERIOD for all fields, including archived fields. Existing text payloads are already valid canonical lists (including singletons); no value, field ID or reference is rewritten. Version 7 is an index-only migration: replace the three unique normalized name indexes on collections, fields and cards with non-unique lookup indexes. All table columns, primary keys, composite foreign keys, unique rating labels and existing rows remain unchanged. Keep database migrations explicit and versioned. Profile backup uses a separate versioned portable JSON format (see below), including stable relationships, archives, rating options, sorting/preview settings and global preferences. Import validates complete data and invariants before a confirmed full-replacement transaction. Generated database files and personal backup files must never be committed.

## Verification

Pure Kotlin normalization/decimal checks were executed outside Android. Instrumentation tests use a separate in-memory database to exercise constraints, rollback, archive/restore and cascading deletion. The user confirmed the initial three instrumentation tests passed on-device. Increment 04 adds a new test covering preview selection and collection restoration; the updated suite and Android build still require device verification.

## Portable profile format v5 (Redesign 2)

UTF-8 JSON root: `format` = `rating-list-profile`, `version` = 5, `preferences` = `{ "language": "en" | "fr", "darkTheme": true | false | null }`, `collections` = array. A null darkTheme follows the device. All keys listed below are present, including null optional values. A collection object contains `id`, `name`, `archived`, `creationOrder`, `sortFieldId`, `descending`, `secondaryFieldId`, `sortStatus`, and arrays `fields`, `cards`, `ratingOptions`, `values`. IDs are canonical UUIDs; name keys are recomputed from normalized names, not exported.

| Array | Object keys |
|---|---|
| fields | id, name, type, position, sortable, primary, archived |
| cards | id, name |
| ratingOptions | id, fieldId, label, position |
| values | cardId, fieldId, text, number, firstYear, latestYear, ratingOptionId, status |

Field/value type names use the stored enum identifiers. Values include exactly the payload columns appropriate for their type; all other payload columns are null. NUMBER is a canonical decimal string; DATE and PERIOD use the text encodings above; Rating points to a rating option ID; Status is the enum identifier. Versions 1–4 are accepted and validated before converting legacy YEAR (firstYear), MONTH_YEAR (YYYY-MM), YEARS (comma-separated years), YEAR_PERIOD (two year endpoints), DATES and PERIODS to the new types in memory. All original IDs and flags remain unchanged. Primary values live in card names. Archived field values and archived collections are included. Import validates references, UUIDs, names, typed columns, creation order, rating scales, and primary/sort/preview invariants before replacement. The transaction explicitly deletes old values before collections and inserts collections, fields, ratings, cards and values in foreign-key order. An empty profile is valid, but still requires replacement confirmation. Maximum file size is 32 MiB. Version 5 has the same JSON structure as version 4, but permits duplicate collection, field and card names; IDs and relationships must remain unique and valid. Older releases do not support version 5 exports. Format version is distinct from Room version 7. Preferences restore is optional and separate from the database transaction.
