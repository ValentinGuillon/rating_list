# First public release checklist

The first public release establishes version 1 of the database, portable profile and supported shared-content formats. Historical development formats are not a supported upgrade path. The current source and committed Room export are authoritative. All future supported public updates need explicit compatibility tests and migrations where applicable.

## Before publishing

- Complete source, documentation, dependency, permission and privacy review. Keep user credentials, personal backups, generated build outputs and signing secrets out of the repository.
- Verify the actual merged manifest and dependency graph, build both variants, run full JVM tests and lint, and run complete connected Android instrumentation on a disposable device. Inspect failures and warnings by cause, not by warning count alone.
- Verify the current application on real devices, including onboarding, bilingual themes, collections and every field category, browsing, edits, images, reminders, local export/import and the shared-profile lifecycle.
- Verify authenticated Drive original reclamation, accepted content retirement, authority seals, exact old-file absence, offline edits and cold recovery from a fresh device. Record the observed scope and remaining practical storage limits. Do not claim constant-size history or untested provider guarantees.
- Use the actual public signing certificate and correct OAuth client, confirm production audience/consent requirements, and test a signed release install on a fresh disposable profile. A debug registration does not authorize the public APK.
- Confirm app label/version, release notes, download artifact, integrity hash and support/privacy information. Obtain final approval before merging/publishing. Never reset a valuable profile or rewrite Git history as part of this release.

See [Testing](TESTING.md) and [Drive setup](GOOGLE_DRIVE_SETUP.md) for the procedures. The checklist is a set of gates, not a claim that they have all passed.
