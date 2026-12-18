# Design system

## Approved colour palette

| Role | Light | Dark |
|---|---|---|
| Primary | #FFCB05 | #FFCB05 |
| Secondary | #E5A52C | #C99529 |
| Background | #FFF0C2 | #2C2116 |
| Collection tiles and Preview Cards | #FFE29A | #80602F |
| Standard buttons | #FFE29A | #4D3B20 |
| Input background | #FFF8DE | #392B19 |
| Navigation bars | #F5D17A | #3E301B |
| Borders | #D6B35C | #806333 |
| Primary text | #3D2B13 | #FFF0C2 |
| Secondary text | #806333 | #DCC18A |
| Text on primary buttons | #382700 | #382700 |
| Duplicate indicator | #A92C38 | #FF9994 |
| Archived indicator | #1D5A9C | #8FCBFF |

Use `RatingListTokens.colors` and the Material 3 theme; do not enable wallpaper-based dynamic colors. Reserve bright yellow for confirmation actions and small accents, not Add Collection/Add Card. Dark Mode deliberately separates card and standard button surfaces. Use primary text for normal-size text on content cards, including their counts: the muted token is insufficiently contrasted on the bronze surface (about 3.31:1); primary text reaches about 5.09:1 there. Muted text is suitable on the main background. Convey duplicate/archive states through text/icons as well as colour. The palette preview and contrast tests are foundation checks, not a complete accessibility audit.

Soft rounded shapes, compact cards, simple outline icons, minimal shadows, moderate information density. Use fixed bars and buttons where specified, with lists and forms scrolling independently. Respect system bar/keyboard insets and touch targets. Temporary component radii (10/14/18 dp) and platform-default typography are initial implementation decisions; refine against the Figma design. Figma uses Inter, but no font files have been added to the Android project yet.

## Screen rules

- Home: untitled fixed top bar, single overflow menu at right for theme, language, Import/Export; centred collection names; scrollable tiles; fixed bottom Add Collection and conditional Archives.
- Collection: back left, centred collection name, overflow right (template editing, rename, remove); fixed Sort/Random above Search; scrolling Preview Cards; fixed Add Card.
- Card View: back and overflow (Edit/Delete) only, no title or bottom Edit; centred labels and values; scrollable content.
- Card Edit: no title; left-aligned form; fixed Cancel/Confirm.
- Template editor: back, collection name input, editable field rows with type/sortable selectors, reorder and removal controls; Name type/sort/first position locked, with no reorder or removal controls; optional field arrows stay aligned, with Up disabled for the first optional field and Down disabled for the last; anchor the moved row at its current screen position when possible; existing field types locked; when a field name gains focus, keep the name, Type and Sortable controls visible above the keyboard whenever they fit; preview configuration; fixed conditional Archives/Add Field and Cancel/Confirm.
- Archive/recovery and selector dialogs should match the shared theme. Exact layout details still need final review.

All labels are localized in English and French. The Home overflow is the latest agreed change and supersedes the older Figma mock with two separate top-bar buttons. The final approved palette also supersedes earlier Figma color experiments. Figma read access was rate-limited during the handoff; the initial foundation implements the agreed color specification, not a pixel-matched recreation of the screens.

Figma working file: https://www.figma.com/design/EVt6tu6OT55ZndpYGx6R3M/Anything?node-id=1005-67
