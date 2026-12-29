# Pre-release review (increment 25)

> Historical review of increment 25, not the current development schema or verification result. See DATABASE.md and CHANGELOG.md for the current model.

Reviewed the committed `RatingList-pre-release.zip` supplied after increment 24, rather than reconstructing the project from successive patches. The archive passed its ZIP integrity check. Application ID: `com.valenting.ratinglist`; minimum SDK 26; Room schema 6; portable profile format 4. Dependency versions and versionCode/versionName are unchanged by this review.

## Checks completed

| Check | Result and scope |
|---|---|
| Domain and preference tests | Original source: 41 test methods, 364 assertions. After the small search optimization and added regression test: 42 methods, 377 assertions. Executed locally with Kotlin/JVM 1.9, a minimal JUnit assertion/runner shim and Room annotation stubs. Not a substitute for the project's actual Gradle/JUnit run. |
| Migration SQL | Tested all five starting schema versions 1 through 5 against the actual checked-in Room schema JSON and migration statements using SQLite. Schema shapes matched version 6; fixture rows, original collection order, archived date values, rating references, foreign-key checks and cascade deletion passed. Full Room migration execution still needs Android. |
| Repository and JSON codec | Type-checked with lightweight Room and Android JSON API stubs. The stubs do not implement database or JSON behavior; real integration tests are still required. |
| Localization | 183 string/plural resource entries in each language; matching keys and format placeholders; no unresolved string/plural references. |
| Palette | Tested the configured normal-text colour pairs against a 4.5:1 threshold. Primary text on light/dark content cards: 10.68:1 / 5.09:1; destructive button text: 5.96:1 / 7.02:1. These calculations are not a complete rendered accessibility audit. |
| Browsing | Synthetic 10,000-card JVM test: case/accent-insensitive search, missing-value filtering and precise decimal ordering returned the expected 4,000 matches in five runs. Repeated regex construction was removed and ASCII normalization fast-pathed. Both implementations returned correctly ordered results. Timings varied considerably on the shared desktop environment; this is not an Android UI performance benchmark. |
| Source archive | No tracked signing-key file, local.properties or default-named personal profile backup found in the supplied archive. |

## Safety review

- Room has explicit migrations and no destructive migration fallback. Foreign keys, unique normalized name indexes, primary-field protections and staged template writes are retained. Card deletion also removes archived field values for that card.
- Profile replacement validates IDs, references, names, rating options and typed values before deleting anything. All database replacement writes are in one transaction. Preferences are stored separately and their failure after a successful database replacement is reported separately.
- Profile backups remain unencrypted JSON with a 32 MiB limit. Export sensitive personal data only to a trusted location outside the repository. Extremely large profiles still need real-device memory and timing tests.
- No INTERNET permission is requested in the checked manifest. However, `android:allowBackup="true"` and the default backup rules permit Android-managed backups depending on device configuration. This policy is unchanged. Choose explicitly whether to retain automatic cloud backup or use manual exports only before release.
- Git now ignores common signing credentials, APK/AAB files and default backup filenames. Keep the actual release key, passwords and all personal backups outside the repository even when the filenames differ. Ignoring a file does not remove a previously tracked copy.
- The application uses LazyColumn for large lists. Browsing still computes and sorts results on the UI thread, and card destinations load collection snapshots. If large real collections cause lag, optimize snapshot queries or move preparation/sorting off the UI thread with appropriate state tests.
- The development-only theme preview and unused fallback strings can remain until a separate cleanup. No risky broad refactor was performed immediately before release.

## Remaining verification on the development machine

1. Export a profile backup and copy it to a safe location before running release or migration tests.
2. With the phone connected and the project synchronized, run from the project root:

   ```sh
   ./gradlew :app:testDebugUnitTest
   ./gradlew :app:connectedDebugAndroidTest
   ```

   The archive contains 67 instrumentation test methods. The standalone run above excludes the two Compose colour unit tests; their configured colour pairs were checked numerically. The Android SDK and actual Gradle dependencies were unavailable in the review environment, so full build, Room integration, JSON codec, file picker, keyboard, navigation, rendering and device tests were not run here. Resolve any failures before releasing. The instrumentation database tests use isolated databases; keeping a real backup is still prudent.
3. Test portrait/landscape or large fonts, a sizable real or synthetic collection, export/import, the current field types, archived records and error paths on the phone.
4. Add the final launcher icon, decide the Android-managed backup policy, and set versionName to `1.0.0` at release. Keep application ID stable.
5. Create a release keystore outside the source repository and keep secure independent backups of the key and its passwords. Build and verify a signed release APK, including release optimization.
6. The current installed debug app and a newly release-signed APK normally have different signing certificates; Android will not install the new APK over the debug app with the same application ID. Export and verify a backup first, then uninstall debug only after the release APK and portable backup are safely available. Install the release APK and import the profile. Subsequent releases must reuse the release signing identity and increase versionCode.
7. Convert the legacy TXT lists after the release is stable. Preserve originals and review ambiguous entries before producing an importable profile.

## Changes in this increment

- Cache the Unicode combining-mark regex and skip normalization for ASCII-only strings, with a regression test against the previous normalization algorithm.
- Add Git ignore rules for signing credentials and distributable binaries.
- Refresh the milestone documentation and record this review.

No database migration, new dependency, UI redesign, release signing or automatic-backup policy change is included. This is a pre-release review and narrowly scoped hardening update, not a declaration that all Android tests have passed.

### Cloud backups (R23)

Verify separate debug and production OAuth clients/projects, actual signing certificate registrations, appDataFolder permissions and quota, cancellation/retry/background execution, recoverable restore, and truthful privacy disclosures before release. See `GOOGLE_DRIVE_SETUP.md`. The implementation deliberately retains unreferenced remote blobs and ambiguous branch history rather than risk breaking concurrent backups.

### R25 Contact release check

The public support mailbox `ratinglist.app@gmail.com` is configured in `app/src/main/res/values/contact.xml`. Confirm its forwarding/reply workflow and recipient-only composer launch on a device. Do not ship an empty support address or embed the developer's private/recovery email, credentials or profile data.
