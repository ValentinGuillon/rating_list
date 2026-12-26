# Manual test profile

The synthetic profile is maintained alongside development: `app/src/androidTest/assets/rating-list-test-profile.json`. It is deliberately an instrumentation asset, not included in the production app. The standalone download is the identical file. Current profile format: **6**, current Room schema: **8**. To regenerate it, run `python3 tools/generate_test_profile.py` from the repository root. The generator uses deterministic IDs and no third-party Python packages.

## Import

1. Copy the JSON to the test phone's Downloads folder.
2. Open **Rating List (debug)** → Home menu → **Import / Export** → **Import profile**.
3. Select the JSON. The app should report 9 collections, including 1 archived collection, and 51 cards. Import replaces all collections and cards in the current debug profile; export anything you want to retain first. Uncheck preference restoration to keep your language/theme.
4. Confirm replacement. Reimport the same JSON whenever you want to return to the original test data.

## Inventory

| Collection (home creation order) | Primary type | Cards | Purpose |
|---|---|---:|---|
| Test lab (first) | Text | 9 | 14 active fields, two of every current type; three archived fields. Duplicate Title fields, duplicate primary values, empty values, archive-only card, multiline notes, precise numbers, dates and periods, Rating and Status. |
| Test lab (second) | Number | 7 | Duplicate collection name, precise decimals, negatives, duplicate zero and empty values; extra filled Rating scale. |
| Notepad primary | Notepad | 6 | Full multiline, long wrapping content, duplicate and empty primary values. |
| Date primary | Date(s) | 7 | Year, month, day, leap day, multiple dates, duplicate and empty values. |
| Period primary | Period(s) | 7 | Independent precisions, multiple periods, duplicate and empty values. |
| Rating primary | Rating | 6 | Custom rating hierarchy, duplicate and empty values. |
| Status primary | Status | 6 | All three statuses, duplicate and empty values. |
| Test lab (archived) | Text | 3 | Archived same-name collection, duplicate cards and preserved values. |
| Empty collection | Text | 0 | Empty collection behavior. |

## Redesign 4 manual checks

Use the first **Test lab** (9 cards). Update its template and try a collection rename, add a field, rename/reorder an existing field, change Primary/Secondary, toggle Sortable, archive one field, delete another, and restore an archived field. The final confirmation should show one Before/After comparison containing every active field in actual order on both sides, aligning retained fields by stable ID, with blank counterparts for added/removed fields and split rows for deliberate moves, with inline changed properties, a collection-name row if renamed, and no duplicate Archive changes section. Archive/restore transitions appear once; permanently deleting an already archived field instead adds a full-width red entry in the dedicated permanent-deletion section above the comparison, with its usage count, shared loss warning and divider. Check that the section is absent when no previously archived fields are permanently deleted, and that multiple same-name archived deletions remain independent. Check green additions only on the After side, red removals on the Before side, and blue modifications on both sides. Unchanged entries remain neutral, even when additions/removals displace them. The exact count of cards that will be deleted must remain visible above the comparison. `Spare rating` has three unused choices: rename, reorder, add and remove them to exercise rating summary entries. The used `Rating` scale remains read-only. Cancel the summary and verify the draft remains intact but saved cards are unchanged; confirm to apply the entire draft. Reopen or reimport to repeat.

Add then remove a temporary field, or change a sortable setting twice. Confirm without other edits: there should be no summary or save. Archive and restore a field without net changes (if its position/Secondary changes, those are real changes and should be listed). Reorder a field from near the bottom to near the top: both columns must remain in their actual order, even when a long field label wraps. The moved field should occupy two rows, each with one blank cell, with its old/new positions and the counterpart-position details. Other fields should remain paired by ID whenever their relative order permits. Check that deleting a field and adding a different field with the same name still produces two rows, each with a blank opposite cell. Only the deliberately moved field should be blue in both columns. Reverse that movement to check no net reorder appears. Try a duplicate collection rename and archived-field name match to verify existing warnings and recovery still work. Switch between light/dark and English/French. Other collections exercise the Redesign 3 typed primaries and sorting behavior. Each includes a card with an empty Primary and only one visible field filled. Clear that field and confirm deletion, or cancel to keep editing. In the first Test lab, an archive-only card exercises the explicit keep/delete decision. Reimport this revised fixture to replace the earlier development fixture containing fully empty cards.

The automated `ProfileBackupTest.manualTestProfileImportsAndCoversEveryCurrentPrimaryType` loads this exact asset through the app codec, checks its invariants, imports it into an isolated in-memory Room database, and checks export/round-trip and browsing. The test data is independent of the persistent manual debug profile. This fixture will evolve as field types and the current profile format evolve; it is not a requirement to retain older fixture formats.
