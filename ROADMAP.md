# Roadmap

| Phase | Objective | Status |
|---:|---|---|
| 0 | Android Studio, initial app build, phone test, GitHub repository | Completed by user |
| 1 | Architecture and specification documentation | Added; review as needed |
| 2 | Colour themes and reusable UI foundations | Completed; user confirmed on-device Light/Dark preview |
| 3 | EN/FR localization and persistent theme/language preferences | Completed; user confirmed on-device testing |
| 4 | Database architecture and Room implementation | Completed; user confirmed all three original Room tests passed on phone |
| 5 | Navigation architecture | Initial graph tested by user; directional animation refinements pending device validation |
| 6 | Home and collection management | Creation, opening, archiving, restoration and confirmed deletion implemented; renaming pending |
| 7 | Template creation/editing | Initial staged creation tested by user; focus, delayed required validation, live duplicates, exit feedback, keyboard dismissal, Add Field focus transfer, primary-position lock and reorder scroll refinements pending device validation; existing template modification pending |
| 8 | Card creation/viewing/editing | Planned |
| 9 | Field types and selection dialogs | Planned |
| 10 | Search, sorting, random | Planned |
| 11 | Archive/recovery | Collection archive/recovery tested by user; archived-only permanent deletion added; field archive/recovery editor pending |
| 12 | Validation and unsaved change protection | Creation draft validation, duplicate handling and discard confirmation implemented; other editors pending |
| 13 | Versioned profile import/export | Planned |
| 14 | Testing and bug fixes | Continuous; final checks planned |
| 15 | Signed APK generation | Planned |
| 16 | Convert and import existing TXT lists | Planned |

Home now supports creation and real database navigation. Create a collection to test the template editor, then return to Home using Back. Archive and restore a test collection, including recovery by typing an archived name. Existing template modification, card entry, sorting/search/random and profile backup are intentionally not yet enabled. Final visual matching against the latest Figma edits remains pending. The database schema is unchanged from increment 03.
