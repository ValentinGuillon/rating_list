# Database and portable format — initial public version 1

Room 2.8.5 with KSP 2.3.16. SQLite file: `rating_list.db`. The first supported database is schema **1**; there is no migration from development formats and no destructive fallback. The actual Room-generated `app/schemas/com.valenting.ratinglist.data.local.RatingListDatabase/1.json` is checked in, with identity hash `34a65aad5d73986821f517c8ce184cc9`. Do not hand-author an exported schema. Once released, retain each real public export and supply explicit tested migrations for subsequent supported versions.

## Current tables

| Table | Contents and constraints |
|---|---|
| `collections` | UUID, name/key, archive and hidden flags, sort field/direction, secondary preview, saved display order (`creationOrder`), `sortStrategy`, nullable `searchCriteria` |
| `fields` | UUID, collection ID, name/key, type, position, sortable/primary/archive flags |
| `cards` | UUID, collection ID, nullable `addedAt` epoch milliseconds; collection/timestamp index |
| `choice_options` | UUID, field ID, label/key and order position; unique field/label key and field/ID |
| `field_values` | Unique card/field pair, collection ID, nullable `textValue`, `numberValue`, `choiceOptionId`, `dateEntryMetadata`; composite foreign keys to card/field/choice option |
| `profile_state` | Singleton profile UUID, revision, state UUID, parent state UUID, local covered state UUID, last backup UUID and UTC time |
| `sync_enrollment` | Stable account/variant, replica, profile/epoch, applied commit/local state IDs, journal revision and causal protocol version |
| `sync_contents` | Shared content fingerprint, bounded encoded byte count and encoded payload SHA-256 |
| `sync_chunks` | Encoded content chunks, keyed by fingerprint and index, at most 128 KiB per legitimate row |
| `sync_commits` | Commit identity, canonical parents, kind/resolution provenance, content FK and independent verified-remote observation flag |
| `sync_image_pins` | Original hashes referenced by retained content snapshots, subject to verified historical-original omission policy |
| `sync_deferred_local` | Exact unpublished live state and causal anchor when history capacity prevents materialization; references enrollment |
| `sync_chain_evidence` | Separately bounded observed/applied/read-fence records, tied to exact account, namespace and replica |

All field values, including Primary, live in `field_values`. Exactly one active sortable Primary occupies position zero. Names may be duplicated, but choice labels within a field are unique after NFC normalization, trimming and locale-independent lowercasing. Stable IDs identify records. Choice labels are user content, never translated; `-` is reserved for absence. Choice options must have at least one actual label. Position zero is first in Default sort mode. `@added` is a reserved sort target, not a field UUID. `sortStrategy` is `DEFAULT` or a canonical `AXIS:ENTRY` token validated against the sort type. `START:FUTURE` and `START:PAST` are valid for Date(s) only; the relative occurrence/distance is derived at browse time and is never stored. `searchCriteria` is a canonical field-ID-keyed token using URL-safe Base64 segments (see `SearchCodec`), independent of the selected sort. It stores only active criteria and valid exact tag/choice references. Choice uses sets of option IDs; Tags uses sets of exact canonical labels plus Any/All mode. Tags have no standalone table or template options. Search criteria are pruned on field archive/deletion, option deletion and loss of the last usage of a tag. Normal card creation captures a real epoch-millisecond timestamp. A historical card may have an explicit null timestamp, meaning unknown. Equal timestamps, negative timestamps and zero are valid. Editing and backup restore preserve the timestamp or its absence. Bulk deletion validates that every requested card belongs to the collection before deleting any in one transaction, including pruning search references. The collection-level `creationOrder` column now represents an editable display slot, not a creation timestamp. Active collection reordering validates the complete original visible active ID sequence and permutes its unique slots transactionally without changing archived slots or other columns. Creation and restoration append to the active list. Near numeric exhaustion, compact existing slots while preserving relative order.

## Typed values

| Type | Stored representation |
|---|---|
| Text / Notepad | `textValue`; single-line for Text |
| Number(s) | `numberValue`, ordered canonical decimal or integer fraction tokens, e.g. `3,-2.5,0,2/4,1/3` |
| Date(s) | `textValue`, ordered canonical date list, with aligned `dateEntryMetadata` |
| Period(s) | `textValue`, ordered canonical endpoint pairs, e.g. `@1/2/1:@1/3,2000:PRESENT` |
| Duration(s) | `textValue`, ordered canonical six-slot duration tokens |
| Choice | `choiceOptionId`, one option UUID from the same field |
| Tags | `textValue`, ordered canonical single-line labels separated by newline |
| Images | `textValue`, ordered distinct SHA-256 original hashes separated by commas |

A missing value has no row. A card must retain at least one active or archived value. The validator rejects mixed or malformed payloads. Number identity retains exact decimal/unreduced fraction representation, while mathematical magnitude is used for range matching. Image and tag identity deduplicate within a field without replacing stored order.

Date precision is explicit: any nonempty contiguous span of year (arbitrary-precision astronomical integer, displayed as positive BC/AD magnitude), month (1–12), day (calendar-valid), hour (0–23), minute/second (0–59). Unknown-year February permits day 29; a monthless day may be 1–31. Existing calendar-only tokens for years 1–9999 AD stay unchanged. Other spans encode as `@start/value/...` with zero-based component index (Year=0, Month=1, Day=2, Hour=3, Minute=4, Second=5), canonical integers and no inferred parts. Only the Year token may be signed; astronomical 0 is 1 BC, −1 is 2 BC, and positive years are unchanged. Year magnitude is limited to 100,000 digits for resource safety (the same limit as exact numbers), not a calendar bound. Leap-year validation uses proleptic Gregorian rules at every magnitude. Period(s) uses the same canonical date tokens at both endpoints, separated by a colon. A fixed End must begin with the same coarsest component as Start. `PRESENT` is a distinct, case-sensitive End token permitted only when Start includes a year. No clock snapshot, inferred component or computed duration is stored. The validator rejects explicitly reversed year-bearing periods, mismatched precision, impossible inferred wraps and noncanonical tokens. For yearless ranges, earlier End wraps once in the immediately missing coarser unit; only valid Gregorian contexts count. Equal endpoints denote zero.

Duration(s) tokens contain exactly six colon-separated slots, in order years:months:days:hours:minutes:seconds. Empty slots are absent components; `0` is an explicit zero. At least one slot must be present. Each nonempty slot is a canonical nonnegative integer (up to 100,000 digits, a resource guard). `2::3:::` is two years and three days; `::::90:` is 90 minutes; `:::::0` is zero seconds. A comma-separated list preserves entry order and repetition. No automatic normalization occurs. Voluntary normalization decomposes exact comparison seconds using average Gregorian years/months and fixed smaller units. Only the explicitly confirmed component representation is stored; the decoder never normalizes it.

## Transactions and invariants

Room enforces unique IDs, option label uniqueness and referential integrity; `CollectionRepository` validates active Primary, current field types, typed payloads, sort/secondary/search references and nonempty cards. Template updates use a frozen snapshot and reject stale edits. All changes execute atomically. Archiving preserves data; permanent deletion cascades. Existing choice options keep their IDs through renaming and reordering, even if used. Temporary unique label keys permit swaps. Removing an option clears only its associated values before deletion; a card whose last stored value disappears is deleted in the same transaction. The confirmation summary and repository use the same predicted set of emptied cards. Archived values count toward survival. Search criteria retain valid choice IDs and active field IDs; removed references are pruned. Field sorting fallback preserves Default/Reverse mode. New options get stable UUIDs. A Tags value preserves insertion/reorder order, trims and NFC-normalizes labels, rejects blank or identical canonical labels, and preserves case-sensitive identity. Suggestions are derived from values, not separate records. When the last usage of a tag disappears, that key is pruned from the saved filter within the same transaction, preserving Any/All mode if any keys remain. An empty tag list is absence. Archived values retain their labels and count toward card survival. No personal data is seeded.

Number(s), Date(s), Period(s) and Duration(s) preserve list order and multiplicity. Canonical encoding validates every member, not the list's order. Empty editor rows never reach storage; absent fields have no value row. Number draft rows use newlines, so a decimal comma is not mistaken for a list separator. Existing canonical scalar numbers are valid one-member lists. Primary duplicate comparison uses a normalized multiset for these four types, including repeated counts but not order; editing equality retains order. Fractions use signed integer numerators and positive nonzero integer denominators. Unreduced numerator/denominator pairs retain their display representation, while sorting uses exact rational arithmetic followed by an unreduced-denominator tie-breaker (larger first, then decimals in ascending order). Duplicate keys use the canonical stored representations, so `2/4`, `1/2` and `0.5` are distinct; sign and leading-zero normalization do not simplify a fraction.

## Portable profile format 1

UTF-8 JSON, maximum 32 MiB (also `profile.json` within an image ZIP). All documented keys, including explicit nulls, are required; unknown fields and unsupported formats/versions are rejected. The root is:

- `format`: `rating-list-portable-profile`
- `version`: `1`
- `metadata`: `profileId`, `revision`, `stateId`, `parentStateId`, `backupId`, `previousBackupId`, `exportedAt`, `contentHash`
- `preferences`: `language` (`en` or `fr`), `darkTheme` (boolean or null), `use24HourClock` (boolean)
- `collections`: array

Collection keys: `id`, `name`, `archived`, `hidden` (required boolean), `creationOrder`, `sortFieldId`, `descending`, `secondaryFieldId`, `sortStrategy`, `searchCriteria`, `fields`, `cards`, `choiceOptions`, `values`.

- Fields: `id`, `name`, `type`, `position`, `sortable`, `primary`, `archived`.
- Cards: `id`, `addedAt` (ISO 8601 instant, exactly representable in signed epoch milliseconds, or explicit null).
- Choice options: `id`, `fieldId`, `label`, `position`.
- Values: `cardId`, `fieldId`, `text`, `number`, `choiceOptionId`, `dateEntries`. Inapplicable payloads are null.
- Date entry: `id`, `reminder` (null or object with `pattern`, `repeat`, `offsetSeconds`, `enabled`, `onceAt`).

Normalized keys are derived. Full profile validation covers IDs, relationships, option positions and labels, canonical typed values, nonempty cards, archives, sort/secondary/search references, unique positive collection slots and nullable card timestamps. Replacement is explicitly confirmed and atomic. Optional preference restoration is separate. An empty profile is valid, an empty card is not.

## Images and reminders

Private originals are named by SHA-256, with staged drafts and exclusive store coordination around checked installation, DB writes and local garbage collection. Archive, pending and selectable conflict references remain protected. Downloading an original creates an independent copy without changing the library.

Profiles without images export as JSON. With images the ZIP contains `profile.json` and one `images/<SHA-256>` per original; no thumbnails. A normal empty `images/` directory entry is accepted. Safe extra valid blobs are tolerated but are not installed unless referenced. Import validates paths, CRCs, hashes, sizes and image content before replacing anything. Limits: 64 MiB/100 million pixels per image, 32 MiB JSON, 100,000 unique image blobs, 32 GiB combined expanded content, 32 GiB plus 256 MiB physical ZIP, at most 100,002 entries.

`dateEntryMetadata` is an aligned ordered list of globally unique occurrence UUIDs. Identical dates can have independent reminder configurations. Reminder config and actual local activation are distinct; portable content excludes activation and the local scheduling/notification ledger. Archive suspends delivery. Date edits preserve occurrence identity and revalidate the configuration; imports offer explicit activation. Non-Date rows have null metadata.

## Identity, backup coverage and synchronization

Fresh profile identity is random, revision 0 with no parent. Every actual committed content mutation advances the revision and state identity atomically. No-op edits, sorting/search, preferences and local reminder activation do not advance shared content. An independent backup UUID and exact content fingerprint describe each exported file. `rating-list-public-content-v1` hashes length-prefixed UTF-8 data in canonical ID order, preserving content and order/position semantics and excluding local settings/activation. Python fixture tooling mirrors Kotlin. It is a consistency check, not authentication. Structurally valid hand-edited content creates a distinct dirty imported revision; intact restored content uses the source identity and backup coverage.

Capture after destination selection, under the image lock. A successful stream close and exact coverage transaction are necessary before recording backup success. Nonempty unenrolled replacement requires the current protective export under the existing policy; shared import uses the checked current frontier and ordinary causal publication. No portable export contains cloud credentials, device identity, journal rows or local reminder activation.

Public content snapshot/delta v1 use RPSC/RPSD, optional journal compression uses RPSZ, wire envelope v1 uses RPSW, and causal commits use public v1 identity. Only the current public format identifiers are accepted. The current authority root marker is `RLP-AUTHORITY-ROOT-PUBLIC-1`. Shared mutation, journal/outbox and enrollment updates use checked atomic SQL transactions; observed remote state does not imply applied state. Chunks, exact payload hashes, pins, causal graph and read fences are verified on reconstruction. Cleanup must preserve recovery of current shared content. See [Synchronization design](SYNC_DESIGN.md) for publication and lifecycle details.

The three deterministic synthetic fixtures are generated with `python3 tools/generate_test_profile.py`. They contain no personal data and are instrumentation assets only.
