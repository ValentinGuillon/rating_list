# Design system

## Approved colour palette

| Role | Light | Dark |
|---|---|---|
| Primary | #FFCB05 | #FFCB05 |
| Secondary | #E5A52C | #C99529 |
| Background | #FFF0C2 | #2C2116 |
| Collection tiles and Preview Cards | #FFE29A | #80602F |
| Destructive button foreground | #FFF0C2 | #382700 |
| Destructive button fill (duplicate/error token) | #A92C38 | #FF9994 |
| Card View field panels (original-palette trial) | #FFE29A | #4D3B20 |
| Standard buttons | #FFE29A | #4D3B20 |
| Input background | #FFF8DE | #392B19 |
| Navigation bars | #F5D17A | #3E301B |
| Borders | #D6B35C | #806333 |
| Primary text | #3D2B13 | #FFF0C2 |
| Secondary text | #806333 | #DCC18A |
| Text on primary buttons | #382700 | #382700 |
| Duplicate indicator | #A92C38 | #FF9994 |
| Archived indicator | #1D5A9C | #8FCBFF |
| Dialog action text | #3D2B13 | #FFCB05 |
| Template summary addition | #285B29 | #A9E6A3 |

Use `RatingListTokens.colors` and the Material 3 theme; do not enable wallpaper-based dynamic colors. Reserve bright yellow for confirmation actions and small accents, not Add Collection/Add Card. Dark Mode deliberately separates card and standard button surfaces. Use primary text for normal-size text on content cards, including their counts: the muted token is insufficiently contrasted on the bronze surface (about 3.31:1); primary text reaches about 5.09:1 there. Muted text is suitable on the main background. Use a distinct amber warning (#8A4300 light / #FFB45C dark) for allowed duplicate collection/card values; archive matches remain blue and invalid/destructive states remain red. Convey duplicate/archive states through text/icons as well as colour. Enabled text-only dialog actions use the dedicated `dialogAction` token (about 9.20:1 against the Light dialog surface and 8.39:1 in Dark). Destructive red labels remain distinct. The palette preview and contrast tests are foundation checks, not a complete accessibility audit.

Soft rounded shapes, compact cards, simple outline icons, minimal shadows, moderate information density. Use fixed bars and buttons where specified, with lists and forms scrolling independently. Respect system bar/keyboard insets and touch targets. Temporary component radii (10/14/18 dp) and platform-default typography are initial implementation decisions; refine against the Figma design. Figma uses Inter, but no font files have been added to the Android project yet.

## Screen rules

- Home: titleless fixed top bar, single overflow menu at right for theme, language, Import/Export; centred collection names; scrollable tiles; fixed bottom Add Collection and conditional Archives.
- Collection: back left, centred collection name, overflow right (template editing, rename, remove); fixed search-icon/Sort/direction/Random/Reset controls (direction, Random and Reset are matching 48 dp square standard buttons with vector arrow, shuffle and reset icons). Search expands on demand with focus and collapses when blank and unfocused; blank search does not enable Reset. Scrolling Preview Cards display a distinct sorting value without a field-name prefix; Notepad sorting displays the complete note. Fixed Add Card.
- Card View: back on the left, square bin/Delete and pencil/Edit actions at the right (Edit rightmost), no title or bottom Edit; Delete retains its confirmation; centred labels above individual rounded content panels, centred values inside, one line per entry for Number(s), Date(s), Period(s) and Tags; centre the stack vertically when it fits, otherwise scroll.
- Card Edit: no title; left-aligned form; fixed Cancel/Confirm. All seven current types can be Primary; all individual values are optional, but the card must contain data. Empty-card creation Confirm is disabled. Clearing all visible values displays the delete/keep-editing decision, including retained archived values and a save option if applicable. Empty Primary is shown as `-` in the preview and Card View. Preserve complete multiline Notepad primary previews; broader preview redesign is deferred.
- Multiple-entry editor: Number(s), Date(s) and Period(s) use a shared two-line row: a weighted value editor followed by vector up/down arrows, then a + Type button with a vector × on the right. Add inserts below the selected filled row, remove confirms, empty placeholders are discarded at save, and removing the final row leaves one empty editor. Numeric input retains individual focus regions; selecting a date or period opens the existing progressive pickers. Tags keep their specialized autocomplete editor.
- Template editor: back, collection name input, Primary field label and selector on one row above the Secondary field label and selector, then editable field rows with type/sortable selectors, reorder and removal controls; the selected Primary has sort/first position locked, with no reorder or removal controls, but new unsaved Primary fields can change type; only the Primary field has a panel header label; optional field arrows stay aligned, with Up disabled for the first optional field and Down disabled for the last; anchor the moved row at its current screen position when possible; existing field types locked; when a field name gains focus, keep the name, Type and Sortable controls visible above the keyboard whenever they fit; fixed conditional Archives/Add Field and Cancel/Confirm.
- Existing-template final confirmation: one scrolling body with duplicate collection warnings, destructive card-deletion counts, and aligned equal-width Before/After columns paired by stable field ID. Both columns preserve their actual order. Added/removed fields leave blank opposite cells, and deliberately moved fields occupy two blue rows at their old and new positions, each with a blank opposite cell and its counterpart position underneath. Unattributed reorders preserve both orders without guessed coloring. Green additions on the After side, red removals on the Before side, and blue modifications on both sides; unchanged fields remain neutral even when displaced. Show changed roles, Sortable and choice options beneath their fields; show archive and restore details only in the main comparison. Previously archived fields that are permanently deleted appear in a separate full-width red section above the Before/After comparison, following any global warnings. Show each archived field and usage count, a shared loss warning and a divider; no blank opposite cells. Explicit archive/delete labels and value counts; fixed Confirm/Cancel actions. No summary for reverted drafts.
- Archive/recovery and selector dialogs use the shared theme. Existing-template editing slides up from below and reverses on Back. Archived-field browsing is initially a dialog to keep its operations within the current draft. Choice fields use editable ordered label rows and reorder/remove actions, even when used. Removing a used choice displays its usage and requires confirmation; at least one actual option remains. Card selectors show `-` and each actual option. Sort selectors show the field and its individual option filters. Tags fields show ordered label rows with edit, up/down and remove controls and an Add Tag action. The entry dialog offers case-insensitive suggestions from the saved field vocabulary. Tapping one uses its exact spelling; confirming typed text preserves its capitalization. Only identical canonical labels are blocked as duplicates. The sort selector offers an indented Tags filter action opening a multi-select checkbox dialog with Any/All radio controls. Exact layout and ergonomics still need device review.

All labels are localized in English and French. The Home overflow is the latest agreed change and supersedes the older Figma mock with two separate top-bar buttons. The final approved palette also supersedes earlier Figma color experiments. Figma read access was rate-limited during the handoff; the initial foundation implements the agreed color specification, not a pixel-matched recreation of the screens.

Figma working file: https://www.figma.com/design/EVt6tu6OT55ZndpYGx6R3M/Anything?node-id=1005-67

- Profile import/export: Home overflow opens a two-action dialog. Import opens the system document picker; a valid profile shows counts, a clear replacement warning, optional theme/language restoration, and an offer to back up the current profile. The destructive replacement button is red.

- Scroll overflow hints (trial): a 24 dp alpha fade at the top or bottom of a scroll viewport only when that direction can scroll. The fade reveals the real surrounding surface and is capped at one quarter of small viewports. No chevrons, extra gutter, touch interception or layout shifts.
