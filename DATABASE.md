# Database — version 11

Room 2.8.5 with KSP 2.3.16. SQLite file: `rating_list.db`. Schema export is configured in `app/schemas/`; the official schema 11 JSON is already committed and remains unchanged for Redesign 10. Do not manually edit schema exports. The application is still in development: there are no registered migrations or destructive fallback. Reset the debug database explicitly when the current schema changes. The release application must not be cleared by a development command.

## Current tables

| Table | Contents and constraints |
|---|---|
| `collections` | UUID, name/key, archive flag, sort field/direction, secondary preview, creation order, optional `sortChoiceId` or `sortTagKeys` |
| `fields` | UUID, collection ID, name/key, type, position, sortable/primary/archive flags |
| `cards` | UUID, collection ID |
| `choice_options` | UUID, field ID, label/key and order position; unique field/label key and field/ID |
| `field_values` | Unique card/field pair, collection ID, nullable typed columns, composite foreign keys to card/field/choice option |

All field values, including Primary, live in `field_values`. Exactly one active sortable Primary occupies position zero. Names may be duplicated, but choice labels within a field are unique after NFC normalization, trimming and locale-independent lowercasing. Stable IDs identify records. Choice labels are user content, never translated; `-` is reserved for absence. Choice options must have at least one actual label. Position zero is first in Default sort mode. A Choice filter references one option ID belonging to the selected sortable Choice field. A Tags filter stores a canonical sorted newline-separated set of exact, trimmed NFC tag labels belonging to the selected sortable Tags field. The token starts with `\nANY\n` (OR) or `\nALL\n` (AND); these markers cannot collide with valid labels. A null token means no filter. The two filter payloads are mutually exclusive. Tags have no standalone table or template options.

## Typed values

| Type | Stored representation |
|---|---|
| Text / Notepad | `textValue`; single-line for Text |
| Number(s) | `numberValue`, ordered comma-separated canonical exact decimal or integer fraction tokens, e.g. `3,-2.5,0,2/4,1/3` |
| Date(s) | `textValue`, ordered canonical date list, e.g. `2010-02-28,@1/2/29,@3/15/30,2001` |
| Period(s) | `textValue`, ordered canonical period list such as `@1/2/1:@1/3,2000:PRESENT,@3/23/0:@3/2/0` |
| Duration(s) | `textValue`, ordered canonical six-slot duration tokens, e.g. `2::3:::,::::90:,:::::0` |
| Choice | `choiceOptionId`, one option UUID from the same field |
| Tags | `textValue`, ordered canonical single-line labels separated by newline, preserving punctuation and Unicode |

The historical integer year columns remain present but are null for all current selectable types. Status and Rating are no longer field types. A missing value has no row. A card must have at least one active or archived value. Date precision is explicit: any nonempty contiguous span of year (arbitrary-precision astronomical integer, displayed as positive BC/AD magnitude), month (1–12), day (calendar-valid), hour (0–23), minute/second (0–59). Unknown-year February permits day 29; a monthless day may be 1–31. Existing calendar-only tokens for years 1–9999 AD stay unchanged. Other spans encode as `@start/value/...` with zero-based component index (Year=0, Month=1, Day=2, Hour=3, Minute=4, Second=5), canonical integers and no inferred parts. Only the Year token may be signed; astronomical 0 is 1 BC, −1 is 2 BC, and positive years are unchanged. Year magnitude is limited to 100,000 digits for resource safety (the same limit as exact numbers), not a calendar bound. Leap-year validation uses proleptic Gregorian rules at every magnitude. Period(s) uses the same canonical date tokens at both endpoints, separated by a colon. A fixed End must begin with the same coarsest component as Start. `PRESENT` is a distinct, case-sensitive End token permitted only when Start includes a year. No clock snapshot, inferred component or computed duration is stored. The validator rejects explicitly reversed year-bearing periods, mismatched precision, impossible inferred wraps and noncanonical tokens. For yearless ranges, earlier End wraps once in the immediately missing coarser unit; only valid Gregorian contexts count. Equal endpoints denote zero. Redesign 9 increased the schema version to 11 to prevent opening data that may depend on the superseded inclusive-end rule; table definitions are unchanged. Redesign 10 retains schema 11. No migration or destructive fallback is supplied.

Duration(s) tokens contain exactly six colon-separated slots, in order years:months:days:hours:minutes:seconds. Empty slots are absent components; `0` is an explicit zero. At least one slot must be present. Each nonempty slot is a canonical nonnegative integer (up to 100,000 digits, a resource guard). `2::3:::` is two years and three days; `::::90:` is 90 minutes; `:::::0` is zero seconds. A comma-separated list preserves entry order and repetition. No automatic normalization occurs. Voluntary normalization decomposes exact comparison seconds using average Gregorian years/months and fixed smaller units. Only the explicitly confirmed component representation is stored; the decoder never normalizes it.

## Transactions and invariants

Room enforces unique IDs, option label uniqueness and referential integrity; `CollectionRepository` validates active Primary, current field types, typed payloads, sort/secondary/filter references and nonempty cards. Template updates use a frozen snapshot and reject stale edits. All changes execute atomically. Archiving preserves data; permanent deletion cascades. Existing choice options keep their IDs through renaming and reordering, even if used. Temporary unique label keys permit swaps. Removing an option clears only its associated values before deletion; a card whose last stored value disappears is deleted in the same transaction. The confirmation summary and repository use the same predicted set of emptied cards. Archived values count toward survival. A selected option filter is retained only while its field and option remain valid. Field sorting fallback preserves Default/Reverse mode. New options get stable UUIDs. A Tags value preserves insertion/reorder order, trims and NFC-normalizes labels, rejects blank or identical canonical labels, and preserves case-sensitive identity. Suggestions are derived from values, not separate records. When the last usage of a tag disappears, that key is pruned from the saved filter within the same transaction, preserving Any/All mode if any keys remain. An empty tag list is absence. Archived values retain their labels and count toward card survival. No personal data is seeded.

Number(s), Date(s), Period(s) and Duration(s) preserve list order and multiplicity. Canonical encoding validates every member, not the list's order. Empty editor rows never reach storage; absent fields have no value row. Number draft rows use newlines, so a decimal comma is not mistaken for a list separator. Existing canonical scalar numbers are valid one-member lists. Primary duplicate comparison uses a normalized multiset for these four types, including repeated counts but not order; editing equality retains order. Fractions use signed integer numerators and positive nonzero integer denominators. Unreduced numerator/denominator pairs retain their display representation, while sorting uses exact rational arithmetic followed by an unreduced-denominator tie-breaker (larger first, then decimals in ascending order). Duplicate keys use the canonical stored representations, so `2/4`, `1/2` and `0.5` are distinct; sign and leading-zero normalization do not simplify a fraction.

## Portable profile format 14

UTF-8 JSON, maximum 32 MiB. Root: `format` = `rating-list-profile`, `version` = 14, `preferences` = `{ "language": "en" | "fr", "darkTheme": true | false | null, "use24HourClock": true | false }`, `collections` = array. Collection keys: `id`, `name`, `archived`, `creationOrder`, `sortFieldId`, `descending`, `secondaryFieldId`, `sortChoiceId`, `sortTagKeys`, `fields`, `cards`, `choiceOptions`, `values`.

- Fields: `id`, `name`, `type`, `position`, `sortable`, `primary`, `archived`.
- Cards: `id`.
- Choice options: `id`, `fieldId`, `label`, `position`.
- Values: `cardId`, `fieldId`, `text`, `number`, `firstYear`, `latestYear`, `choiceOptionId`. Inapplicable payloads are null.

All documented keys are present including nulls. Name keys are recomputed. Import accepts the current version only and rejects unsupported versions before replacement. Complete validation checks IDs, relationships, option positions and labels, payloads (including canonical tag lists and exact case-sensitive identity), nonempty cards, archives, sort/secondary/filter references and collection order. Replacement is explicitly confirmed and atomic; old values are deleted before old collections, then new collections, fields, options, cards and values are inserted in foreign-key order. The optional preferences restore follows the database transaction. An empty profile is valid, but an empty card is not.

The fixture in `TESTING.md` is the current synthetic test profile, not production seed data. Tests cover current-profile round trips, rejected invalid data, choice editing, constraints, archive preservation, deletion and a real on-disk database reopen. Earlier schema/backup versions are documented historically in `CHANGELOG.md`; they are not supported by this development build.
