# Functional specifications

Status: agreed requirements and explicitly identified open decisions. Implementation is tracked in ROADMAP.md.

## Terminology

- Collection: a group of cards sharing a template.
- Template: the ordered set of fields used by a collection.
- Field: a named, typed definition; Value: a card's content for that field.
- Card: one item in a collection. Preview Card: its compact list representation.

## Collections and templates

Home lists active collections by centred name (a card count is optional). Add Collection opens the template editor and requires a collection name and valid fields. Confirm creates the collection and opens it. A collection owns its template. Collection names are unique globally; card names are unique within their collection; field names are unique within a template. Comparisons are case-insensitive and ignore leading/trailing whitespace. Archived collections/fields continue to reserve their names.

Collection creation focuses the collection name immediately; adding a field focuses its name. Empty required names are marked red only when the input loses focus or Confirm is attempted; a newly added input stays neutral while typing. Active duplicate names are checked live, including while focused, with both conflicting field names marked red; red duplicate conflicts block confirmation immediately. Archived matches retain live blue recovery feedback. A previously unchecked required-name error permits a confirmation attempt to reveal it, but invalid data is never saved; once every outstanding error is revealed, Confirm is disabled until corrected. Validation feedback is suppressed while saving, asking whether to discard, and leaving an editor, including during its outgoing navigation animation. A tap outside text inputs clears focus and dismisses the keyboard without intercepting the tapped control; scrolling does not count as a tap. Add Field is a focus-transfer exception: the new input receives focus without deliberately dismissing the keyboard, and the previously focused name is validated as focus leaves it. Dismissing an open keyboard with Android Back (button or gesture) clears focus and validates the input without leaving the editor. Back with the keyboard closed follows normal navigation. Opening a selector or rating-scale dialog clears underlying text focus, so closing it does not reopen the keyboard.

Every template has a mandatory primary Name field, of type Text. It is always sortable and cannot be removed, archived, or changed to another type; its display name can be edited, but its position is fixed at the top. The Primary field has no move or removal buttons; the first optional field cannot move above it. Up/down buttons remain aligned for all optional fields, and reordering keeps the moved row at the same viewport offset whenever the scroll range allows. All other fields may be added, renamed, reordered, made sortable/non-sortable, archived or permanently deleted. An existing field's type cannot be changed; a new unsaved field's type can. A template's changes remain staged until Confirm, and are committed atomically. Cancel never changes stored data.

An active duplicate name is marked red and prevents confirmation. An archived duplicate is marked blue, can be confirmed, and triggers an explicit confirmation listing objects that will be restored. An archived field retains its original type, values, and rating scale. A restored field may be repositioned and its sortable flag changed. Recovery must not erase the existing values. Archived collections preserve their templates and cards.

## Field types

| Type | Meaning |
|---|---|
| Text | Single-line text |
| Long Text | Multiline text |
| Number | Numeric values, including decimals |
| Year | Year selector rather than free text |
| Year Period | First and latest release year; latest >= first |
| Rating | Ordered options, custom per field |
| Status | Ongoing, Completed, Canceled |

Status is independent of release dates: an ongoing item can have a latest release year in the past. Do not substitute the present year for its known latest release. The precise presentation/linkage of Year Period and Status remains open.

Default rating scale, highest to lowest: S, A+, A, A-, B+, B, B-, C+, C, C-, D+, D, D-, E+, E, E-. The user can customize labels and order per Rating field. Options have stable IDs so renaming or reordering preserves values; removing an option in use must allow replacement or clearing, with explicit confirmation. Empty ratings are permitted. An automatic plus/minus generator was suggested but is not yet a requirement.

## Cards and previews

The primary Name value is required; all other values are optional. A collection can choose one secondary preview field (e.g. Rating). The current sorting field is additionally displayed when it differs from Name and the secondary field. The secondary value may be absent. The preview role configuration is distinct from field ordering and sortable flags.

Open a card to view all active fields. View labels and values are centred, even multiline. Edit Card uses left-aligned labels and inputs and fixed Cancel/Confirm actions. Cards cannot be archived: permanent deletion is confirmed and removes all associated values, including values of archived fields.

## Collection browsing

Default sorting is by Name. Sortable fields can be selected and sort direction reversed. Missing values stay at the bottom in either direction; ties use alphabetical Name. Each collection remembers its sort field and direction. When its sorting field becomes unavailable or non-sortable, use Name. Status order: Canceled, Completed, Ongoing (reversed for opposite direction). Proposed Year Period ordering: first year then latest year.

Fixed top controls: back, centred collection name, overflow menu; Sort and Random above Search. Preview Cards scroll, with a fixed Add Card button at the bottom. Random opens a full Card View. Proposed search behaviour: live case/accent-insensitive Name substring, clear action, preserve sorting; proposed random scope: current search results or entire collection if no search. These search/random details need final confirmation.

## Archive and recovery

Removing a collection or optional field offers Archive / Delete permanently / Cancel. Permanent deletion requires explicit confirmation. Field removal shows the number of cards with non-empty values for that field. Archive preserves data; deletion destroys the associated data. Archived Collections is available from Home only if archives exist; Archived Fields is available from its template editor only if archived fields exist. Recovery can occur via archive lists or an archived duplicate during creation/editing. Card deletion is permanent only.

## Navigation and editing

Use stack navigation: Home -> Collection -> Card View -> Edit Card. Back returns to the previous screen without reopening closed cards. Creation confirmation replaces the creation screen with the new collection, so Back returns to Home. On editing screens, Back is equivalent to Cancel, after dismissing keyboard/dialog as appropriate. Confirm discard only when actual staged data differs from its original snapshot; if edits were reverted or no changes were made, no dialog. Discard choices: Keep editing / Discard. Returning to a collection preserves search, scroll position and sort, including after Random. Updated cards are reflected in the list. Back on Home exits.

## Language, appearance and profile

Home has an untitled top bar with one overflow (vertical dots) action at the upper right. Its menu contains the alternative Dark/Light mode with moon/sun icon, EN/FR with globe icon, and Import/Export with transfer icon. Theme and language actions apply immediately, close the menu and preserve the current data and screen. Preferences persist independently. Initial default: English and system theme until the first manual theme choice. App labels are English/French; user-entered names, custom rating labels and values are not translated.

Export includes all collections, templates, cards, archived content, rating scales and preferences in one versioned backup. Import validates a selected backup, asks for confirmation, and offers a backup of the current profile before replacement. The exact merge/replace policy and format migration rules remain to be finalized before implementation. Existing TXT lists will be converted separately, with ambiguous legacy entries reviewed; raw TXT parsing is not a required in-app feature.

## Not in initial scope

Online account, Play Store publishing, media metadata service, or cloud sync. No internet access is required for normal collection management. The app is designed for personal installation and future feature additions.
