# Redesign 11 — Advanced search lab

Use the supplied format-15 synthetic profile in Rating List (debug), not your personal profile. It contains 12 collections and 115 cards, including the new 14-card **Advanced search lab**. Film titles are fictional test records, not factual filmography. Reset browsing before each independent exercise; choose Added (Default) if you want results in the exact order listed below.

## Controls

- Sort lists Added and the sortable fields; Options appears beside Sort only for fields with entry strategies. The sort direction remains independent of the chosen strategy. Single-group Options apply immediately when a row is tapped; Period Options remain staged until Confirm so both groups can be edited.
- Open the square Search button using the magnifier or the number replacing it. Both states retain the same bordered 48 dp footprint. The expanded quick control edits the current sort field (Primary when sorting Added). Tap the square **Advanced search** icon (a magnifier with query lines) directly beneath Search and to the left of the quick control to edit any active field, including Actors and Notes, which are deliberately nonsortable.
- Quick Text and Notepad search have a separate square X button on the right. It remains visible when the input is empty (disabled), keeps the input width stable, and clears only that field while preserving other active criteria. For example, combine Title `Comedy` with Genre `Comedy`, then clear Title from the quick search: the active count drops from two to one and Genre remains selected.
- Structured fields show their field name alone when inactive, with a criterion summary when active. Text/Notepad inputs align with these buttons and match the 48 dp minimum height at normal font scale; larger accessibility text can expand naturally. All advanced rows have separate 48 dp square vector clear buttons, disabled when empty. Confirm a structured form to return to the advanced form, then Confirm the advanced form to apply its combined criteria. Cancel discards that form's changes.
- The count in the search button is the number of active *fields*, not the number of tags/options/range bounds. Closing search preserves criteria. Reset clears them. Normal and advanced search edit the same criteria.

## Exact expected search results

These results were obtained using the actual production domain matcher on the regenerated fixture, at a fixed clock of 2026-12-27 12:00. They are independent of sort strategy and direction, except for result order. The following exercises start with no criteria.

| Exercise | Search criteria | Expected cards (Added, Default) |
|---|---|---|
| Combined film search | Actors: Jim Carrey; Release: From year 1990, To year 2010; Genre: Comedy | **4:** Coastal Comedy, City Detective, Summer Rehearsal, Missing Runtime |
| Arbitrary Choice selection | Rating: S and B, no intervening options | **5:** Coastal Comedy, Snowbound Adventure, Midnight Mystery, Early Sketch, Missing Runtime |
| Tags Any | Genre: Comedy, Adventure; Any | **9:** Coastal Comedy, City Detective, Snowbound Adventure, Summer Rehearsal, Future Laughs, Early Sketch, Long Voyage, Missing Runtime, Unknown Release |
| Tags All | Genre: Comedy, Adventure; All | **2:** Coastal Comedy, Snowbound Adventure |
| Exact numerical magnitude | Score: Exact 0.5 | **5:** Coastal Comedy, City Detective, Snowbound Adventure, Summer Rehearsal, Unknown Release |
| Inclusive duration bounds | Runtime: Range, From 90 minutes, To 2 hours | **5:** Coastal Comedy, City Detective, Snowbound Adventure, Summer Rehearsal, Unknown Release |
| Independent date components | Release: Month December, Day 25; no Year | **2:** Summer Rehearsal, Winter Short |
| Accent-insensitive Notepad | Notes: CAFE | **2:** Coastal Comedy, City Detective |
| Nonsortable field | Actors: Jim Carrey | **8:** Coastal Comedy, City Detective, Midnight Mystery, Summer Rehearsal, Future Laughs, Early Sketch, Missing Runtime, Unknown Release |

For the combined search, open Advanced search, select Jim Carrey in Actors and Comedy in Genre, and use the Release date search form's From and To buttons to enter year-only bounds. Each year selection returns directly to the search-bound overview; confirm the year-only date draft. The same no-progression rule applies to other search components and Period query endpoints, while card-editor progression is unchanged. Summer Rehearsal matches because its 2010-12-25 entry is inside the inclusive year range even though another release entry is in 2012. The button count must be 3. Sort by Rating and then by Runtime: the four results stay visible. Missing Runtime is muted when sorting Runtime, remains clickable and must never be picked by Random in that mode. Switching to Added removes its muted appearance; it can then be chosen by Random.

## Period relationship exercises

In Filming search, select the query interval **2000 to 2010** (both endpoints year-only), then select the relationship and confirm. These five modes have independently verified expected sets:

| Relationship | Expected cards |
|---|---|
| Inside | **2:** Midnight Mystery, Missing Runtime |
| Contains | **1:** Long Voyage |
| Overlaps | **5:** Snowbound Adventure, Midnight Mystery, Summer Rehearsal, Long Voyage, Missing Runtime |
| Starts within | **3:** Midnight Mystery, Summer Rehearsal, Missing Runtime |
| Ends within | **3:** Snowbound Adventure, Midnight Mystery, Missing Runtime |

Overlaps includes containment and touching boundaries. Starts within does not match a period that merely ends inside. Period intervals use the established minimum-finer-component convention: year-only End 2010 means 2010-01-01 at midnight. This is intentionally different from a Date(s) range's inclusive year-prefix bound, which includes all of 2010. A year-bearing query interval does not match a yearless interval by inventing a year. Same-coarsest yearless comparisons consider valid recurring calendar occurrences including wraps. In Period primary, also try a yearless time-only interval; compare wrapping periods with Starts within and Overlaps. Exact duration criteria use displayed calendar/elapsed quantities, and duration ranges compare possible actual elapsed seconds against the average-Gregorian standalone bounds. Combine Start/End/Present-only and Duration conditions to check that a single saved period satisfies all active conditions.

## Sorting exercises

1. Choose Added / Default. Expect the twelve known-timestamp cards in newest-first order: empty-title card, Winter Short, Unknown Release, Missing Runtime, Long Voyage, Early Sketch, Future Laughs, Summer Rehearsal, Midnight Mystery, Snowbound Adventure, City Detective, Coastal Comedy. The two Undated Project cards have unknown creation timestamps and remain muted and last. Reverse reverses the known timestamps, not the unknown group. Edit either a known or unknown card and confirm its timestamp does not change. Add a new card: on a device with a later clock than the fixture dates, it appears first in Default. Delete one and verify surviving relative order. Export/import format 16 and verify both known and unknown timestamps survive.
2. Sort Score. Open Options and try First, Last, Lowest, Highest. Long Voyage has entries 12, 3, 25; Summer Rehearsal has 3, 0.5. The selected representative changes without modifying saved order. Equal numeric magnitudes still use the existing fraction tie-break order. Reverse changes direction, not strategy.
3. Sort Release; try the four ordinary date strategies. Summer Rehearsal contains two different years. Yearless Winter Short remains in its coarsest-component group in both directions. Empty entries are at the bottom. R14 R5 adds Future/Past: compare the nearest valid occurrence across precisions. Winter Short recurs annually and qualifies in both modes; fixed dates qualify only in their appropriate direction (or both if the current time falls in their precision interval). Reverse changes distance order, not the closest occurrence or displayed entries. Ineligible cards are muted, remain accessible and stay outside Random. See the R5 manual checks in TESTING.md.
4. Sort Filming, open Options, change Start to End or Duration, and try the entry strategies. Long Voyage has the longest anchored range. Use Period primary to exercise multiple entries, Present, BC/AD, wrap and ambiguous durations. Duration sorting uses exact elapsed lower bound, then upper bound, not display text.
5. Sort Runtime; Long Voyage contains 80 minutes and 3 hours. First/Last and Shortest/Longest select the appropriate magnitude without normalizing stored values.
6. Sort Genre. Compare Alphabetical and First; the first entered tag is not necessarily the alphabetically earliest. Changing the option does not change stored tag order or the search.
7. Under Runtime, the empty-value cards are Missing Runtime, both Undated Project cards, and the empty-title card. They must be muted in both themes and directions, stay last, remain clickable and never be chosen by Random. To get only empty-value cards, search Title for `Undated` in Advanced search while sorting Runtime; Random must be disabled. Reset and choose Added; search Title for `Undated` again (quick search uses Primary in Added). Both cards have unknown creation order, so remain muted and Random stays disabled. Switch to Title: the sole Primary search clears under the existing rule; search for `Undated` again and both become ordinary cards eligible for Random. To test a different case, search Actors for Jim Carrey and sort Runtime; Missing Runtime is muted. Switch to Added: its known creation order makes it an ordinary card and eligible for Random.

## Persistence and interaction exercises

- Reset; search Primary for `Comedy` using quick search, then change sort field. This sole Primary criterion must clear. Repeat with the same Primary criterion entered through Advanced search. Search Actors alone, then change sort field: it must persist. Combine Primary and Actors, change sort field: both must persist. Changing direction or Options never clears criteria.
- Select Rating S/B, close and reopen Search, verify both options are checked. Sort by another field, confirm the Choice criterion is still active, then open Advanced search to edit it. Repeat for Tags Any/All. Removing a selected Choice option or the last saved usage of a selected tag should prune only that invalid selection. Archived fields must not appear in Advanced search.
- Edit a structured criterion and cancel the inner dialog; the advanced draft must retain the previous value. Confirm the inner dialog and cancel the outer advanced form; the visible list must remain unchanged. Confirm both to apply. Clear one field: the count decreases by one. Reset: all criteria disappear and the list returns to Primary Default and the top.
- Open a card and return, leave the collection and reopen it, restart the app, and export/import the current profile: active search and sorting preferences should remain saved. Check rapid typing, opening/closing Search and changing sorting immediately after typing. Verify the count has a fixed footprint and is readable at your phone's font/display scale. Check the compact Sort/Options row, scroll triangles, keyboard and fixed dialog actions in both languages and themes.

## R8: compact card-entry controls

Edit a card with Number(s), Date(s), Period(s), Duration(s) and Tags. All five multi-entry types now use the same compact layout: input/value, Up, Down, and X in each row, and one Add below the last entry. Empty fields show only Add. For Date, Period and Duration, Add opens the existing component editor; confirming a value appends it, while Cancel or an empty confirmation leaves the list unchanged. For Number(s), Add appends and focuses a button-height inline input. Verify the empty primary opens no keyboard until Add is tapped, fractions and decimal commas work, a blank row disables further Add actions, and a blank draft is omitted on save. Reorder repeated entries and confirm removal of individual occurrences. Removing the last entry leaves only Add, and the card-level empty-value decision still applies. Long values may wrap rather than being truncated. Open a Duration entry or a Duration search bound: each labelled numerical input should align with its adjacent 48 dp clear button at normal font scales. Verify explicit zero, independent components, invalid-value feedback, IME Next/Done, Normalize, Cancel and Confirm. Larger accessibility font scales may expand the inputs rather than clipping their text.
