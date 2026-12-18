# Database plan

Status: conceptual design only. No Room entities or database migrations have been implemented.

Use a dynamic field model rather than separate fixed schemas for anime, films, etc. Each collection owns one template. A field definition and its value have independent stable identities.

| Proposed table | Responsibility |
|---|---|
| collections | Stable ID, name, normalized name, archive flag, secondary preview field reference, sorting field/direction |
| fields | Stable ID, collection ID, name, normalized name, type, display order, sortable flag, archive flag, primary Name role |
| cards | Stable ID, collection ID, primary Name value and normalized Name (exact source-of-truth choice to be finalized) |
| field_values | Card ID, field ID, typed value; unique card-field pair |
| rating_options | Stable option ID, field ID, label and sort order |

A template is represented by the collection's ordered field definitions; a separate template table is not necessary unless reusable independent templates become a requirement. A value must refer to a field belonging to the same collection as its card. The exact typed-value representation, ID format, null handling, normalized name implementation and Name storage are open schema decisions. Avoid storing an independently editable duplicate Name value. The proposed use of normalized keys and database uniqueness constraints must preserve archived name reservation and case-insensitive uniqueness.

## Invariants

- Enforce one mandatory immutable-type Text Name field per collection, with sorting always enabled; require a non-empty Name on every card.
- Names reserve uniqueness including archived collections/fields. Card names are scoped by collection.
- Archived fields and their values remain in the database; archived collections retain their fields and cards.
- Permanent deletion removes only the appropriate related records, including archived values. Card deletion removes all its values.
- Field values must match the field's type. Rating references use stable option IDs. Year Period must have valid chronological ordering if both years are provided.
- Reordering and renaming preserve IDs and values. Sorting and preview references must be repaired or validated on deletion/archiving; disabled or removed sort field falls back to Name.
- Template confirmation, recovery, deletion and profile replacement use transactions. No writes during staged editing.

## Backup and migration

A versioned portable JSON format is planned, separate from Room's physical SQLite schema. Include stable relationships, archives, rating options, sorting/preview settings and global preferences. Validate complete backup structure and invariants before changing data; commit only after confirmation and offer an export of the existing profile. Retain schema migration paths rather than destructive migrations for real user data. Define exact backup versioning, import conflict policy and database constraints at the database/backup milestones.
