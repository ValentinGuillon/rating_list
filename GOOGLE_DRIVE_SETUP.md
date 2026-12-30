# Rating List — Google Drive setup and validation (Redesign 14 R23)

## Current R15 R57 transition (supersedes the R14 workflow below)

The shared-profile implementation is now available in the source for both debug and release namespaces. All nine main debug live synchronization scenarios, actual Drive retirement, and fresh-device recovery after retirement were reported successful. Final regression, production signing/OAuth validation and public distribution are not complete. Do not install an experimental release over valuable existing data.

- New connections share or retrieve the current profile. Existing legacy-only connections require the explicit Restore and share a backup / Share current profile decision; an old automatic-backup preference does not authorize enrollment. Do not automatically restore or replace an unrelated nonempty profile.
- Both variants stop legacy uploads and pruning, including previously queued legacy workers. Existing supported format-19 manifests and originals remain available read-only; a restore uses the checked local replacement path and protective export when required. Shared synchronization uses a different namespace. No legacy cloud files are removed by this transition.
- Use the actual package and signing certificate for each OAuth client; debug and release histories remain separate. Update all clients of a shared account/variant together. There is no automatic conversion from a debug Drive profile to release.
- Before public distribution, verify the signed release, supported older local database/portable versions and production authorization using disposable data; preserve a manual export of any important library. The source change is not proof of those checks.
- For connected instrumentation, pass `-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true`. Prefer normally disconnecting disposable test registrations before full instrumentation; the option is not a guarantee against every possible test-induced reset. An uninstalled or reset installation cannot send its terminal event and will remain registered until expiry.

The following R14 setup information is retained for OAuth configuration and historical legacy-backup behavior. Its old automatic backup, retention, and device acceptance steps are no longer the current shared-profile workflow.

## What the app does (historical R14 workflow)

Google Drive is entirely optional. Manual JSON / image ZIP backup and offline use are unchanged. Import / Export contains the Google Drive section. The app asks for the private `https://www.googleapis.com/auth/drive.appdata` scope only. Google Play services supplies short-lived tokens on demand; no token, OAuth secret, refresh token or password is stored by Rating List. The linked account and last remote receipt are device-local (`noBackupFilesDir/drive-link.json`), not exported or restored by the portable profile. Disconnect cancels this device's backup work and leaves local and remote data intact. It does not revoke the Google account grant; this can be managed separately in Google Account security settings.

Each cloud backup consists of immutable format-19 profile JSON and SHA-256-addressed original image blobs in `appDataFolder`. The debug/release namespaces are distinct even if a Cloud project is accidentally shared. Separate Cloud projects are recommended as a stronger isolation boundary. The app does not read or write the user's normal Drive files. Backups use the user's Drive storage quota; they are not app-level end-to-end encrypted. The private app folder can be removed by the user or Google; retain important independent manual backups.

A successful remote upload requires verified size and SHA-256 (read-back verification if Drive does not expose a checksum). The JSON manifest is uploaded only after the referenced images have been verified. Reused image files are not uploaded again. Partial uploads are not complete backups. WorkManager retries interrupted work, reusing completed blobs; the resumable transport starts a new session for an interrupted individual file, rather than persisting upload session URLs. Very large uploads may need several work runs. An uploaded snapshot cannot clear the amber indicator for a more recent local state. Sort/search, settings and local reminder activation do not trigger uploads.

Automatic work is eligible two minutes after the latest content revision, subject to network availability and Android scheduling. A 15-minute catch-up job ensures an eligible head is eventually enqueued if the app stops between commit and enqueue. A new edit supersedes an older queued state; completed historical snapshots remain immutable. No fresh revision-zero profile is uploaded. An existing remote history requires an explicit Restore / Keep current profile (or Start new profile) / Later choice before uploads. Later remains paused across restarts. A restore validates JSON and every referenced image into a draft before invoking the existing replacement confirmation. A nonempty local profile still needs its successful protective manual export. Imported reminders always require the existing explicit activation step. No automatic import or synchronization/merge exists.

Retention: five newest committed backups per profile, plus all branch tips that cannot safely be proven superseded. Cloud ancestry follows the portable `previousBackupId`; manual exports or interrupted receipts can leave missing links, in which case extra snapshots are intentionally preserved. Corrupt/unrecognized manifest metadata disables pruning without hiding intact backups. Shared images are never garbage-collected remotely in R23: another device could be publishing or restoring them. This avoids destructive concurrent cleanup; orphan images and ambiguous histories may consume additional storage. Retention and deletion apply only to this variant's own profile manifest files, never to another profile or variant. A safe remote blob collection protocol would be separate future work.

## Register the debug application once

You need a Google account and a Google Cloud project. No Rating List server, Firebase, client secret, API key, `google-services.json`, web OAuth client or private signing-key transfer is required for this direct device authorization flow.

1. In Android Studio's project terminal, run `./gradlew signingReport`. Find the **debug** variant's SHA-1 fingerprint. Use the existing debug signing configuration; do not generate or replace a signing key just for Drive.
2. Open Google Cloud Console (`https://console.cloud.google.com/`), create/select a dedicated **Rating List Debug** project. In APIs & Services > Library, enable **Google Drive API**.
3. Open Google Auth Platform. Configure Branding (app name, support email, developer contact), and Audience. For a personal development test, choose External / Testing when appropriate and add your own Google account under test users. A Workspace-only Internal app is an alternative only if your organization's policy permits it.
4. Under Data Access, add the non-sensitive Drive appdata scope `https://www.googleapis.com/auth/drive.appdata`. Do not add full Drive access. Under Clients, create an OAuth client of type **Android** with package `com.valenting.ratinglist.debug` and the debug SHA-1 from step 1. Save it. The Android authorization API uses the package/signing registration; no client ID needs to be pasted into this app source.
5. Install the debug build on the phone, open Home > Import / Export > Connect Google account. Choose your test account and approve the requested private Drive access. If authorization fails, verify the project, API enablement, OAuth audience/test user, package name and SHA-1; Google configuration may take time to propagate. Do not send passwords, OAuth tokens, client secrets or signing keys in chat.

Release registration is separate: create a production project/client for `com.valenting.ratinglist` using the certificate actually signing the distributed app (Play App Signing certificate if applicable). Configure truthful branding/privacy disclosures and any applicable verification/publishing requirements before public distribution. Never use the debug project's cloud history as a release user's backup. The app does not require Google Play services to use the offline/manual-backup features.

Official references (checked at R23 implementation):
- https://developer.android.com/identity/authorization
- https://developers.google.com/workspace/drive/api/guides/appdata
- https://developers.google.com/workspace/drive/api/guides/manage-uploads
- https://developers.google.com/workspace/drive/api/reference/rest/v3/files/list
- https://developers.google.com/workspace/drive/api/guides/properties
- https://developer.android.com/develop/background-work/background-tasks/persistent

## Device acceptance checklist

Use the existing synthetic format-19 profile, never test destructive restores with your only copy of personal data. Preserve any important current data manually. No schema reset is required merely to install R23.

1. With no Google account connected, verify manual backup, reminder bell, Home indicator, collection browsing and editing still work, including airplane mode. No permission/consent prompt should appear automatically.
2. Connect a configured debug OAuth test account. On a first empty Drive history, automatic backup is enabled. Change one card and verify the amber indicator appears; after a successful remote backup, check that it disappears and the last Drive backup time is displayed. The actual delay can be longer than two minutes. Use Back up now for immediate queued work.
3. Change a card with no network. No false success. After reconnecting, allow background work to run. Check the latest state is protected, then verify no redundant automatic backup for sort/search changes. Manual export should still clear the indicator independently.
4. Create two successive versions with the same images; inspect the history list. Confirm older versions, collection counts and reminder counts are shown. Restore an older version: the protective current-profile manual export is still required, and no local data changes until Replace is explicitly confirmed. Verify restored images and the reminder activation offer.
5. Disconnect: local data and manual backups remain. Reconnect: existing history offers Restore, Keep current profile/Start new profile, or Later. Later must not upload. Explicitly keep the current profile to enable backups, or explicitly restore one. On a genuinely fresh installation connecting to existing history, no empty snapshot is uploaded.
6. Disable automatic backups, edit a card, verify no automatic upload; Back up now still works. Disconnect or revoke the app's access from Google settings and check that failed authorization never clears a newer amber warning.
7. On synthetic data only, create seven or more successive successful cloud versions without intervening manual exports. A linear history should retain five. Use another device or restore an older version and modify it independently; verify the divergent tip remains available. Do not clear the debug app's storage until the protective exports and existing Drive snapshot have been checked.
8. Check both EN/FR, light/dark, compact phone display settings, no login requirement, and a real-device cold start/reboot/background retry.

Standalone and fake-Drive tests cannot prove OAuth registration, Android scheduling, API transport or live remote quota behavior. Those checks require an actual Google Cloud project and phone. R23's schema remains 15; portable profile remains format 19.
