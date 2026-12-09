# ADR 0036: User-initiated GitHub update checks

- Date: 2026-11-09
- Status: implemented, verified and shipped in 1.1.0 (versionCode 15, 2026-11-09).
  Renumbered from 0034 to 0036 on 2026-11-11 because 0034 already names the
  session-bound connection-monitoring decision.

## Scope and architecture

The maintainer requested an in-app update checker, with user choice over including
prereleases. The existing app has no updater. Published releases already include
`BUILDINFO.json` with the Android version code, APK name/hash and signing certificate.
The connection service, protocol and audio modules have no role in checking updates.

Add a private updates Activity, an independent state controller, a small HTTPS
adapter and a channel preference store inside `app`. Opening the page is the
explicit check action; rotation keeps the same controller. There is no startup,
background or periodic check, APK installation permission, silent download or install.
The browser handles user-requested APK downloads and Android handles installation.

MainActivity and MainScreen exceed approximately 300 lines. Keep this change to
one navigation callback and menu item; do not add HTTP or update state to them.
Further growth should extract their navigation composition separately, preserving
their existing service binding and PTT lifecycle tests before moving those duties.
Each new component stays below 300 lines and has one responsibility.

## Release selection and trust boundaries

- Stable is the default. Users may include prereleases and persist that choice in
  a new `ts3_updates` DataStore, without touching existing preferences.
- Stable checks GitHub's latest published stable release. Including prereleases
  examines up to 100 recent public releases and compares the most recently published
  non-draft candidate with GitHub's latest stable, selecting the higher versionCode.
  Future published APK version codes must increase across both
  channels; editing a release body must not act as a version update.
- Compare `BUILDINFO.json` versionCode, never lexicographic names or tag strings.
  Equal names with higher codes are updates; lower codes are never offered as upgrades.
- Require matching release assets and bounded metadata from this repository. Only
  HTTPS official repository release URLs and GitHub's asset redirect hosts are used.
  Release descriptions are native Markdown display text, never instructions or executable content.
  Markwon 4.6.2 and its tables/tasklist/strikethrough extensions render headings,
  emphasis, lists, quotations and code without an HTML/image-loading plugin or WebView.
  Links and images retain labels/alt text but cannot navigate or fetch remote content;
  official release/download actions remain the only browser entry points.
- Show installed/release compatibility separately: unsupported Android versions or
  different app IDs/signatures must not promise an in-place upgrade. Never suggest
  uninstalling or clearing user data to resolve incompatibility.
- Network, rate-limit, missing release and malformed metadata are distinct outcomes;
  failed checks never claim that the app is current. Requests and responses are
  bounded; no identity, server settings, chat content or recordings enter requests.

## Compatibility and verification plan

Existing constructors, storage formats and app version/signing configuration remain
unchanged. The only new stored setting is the user's update channel. Public GitHub
assets are read-only; this task does not publish releases or alter tags.

Use independent JVM tests for comparison, trusted URLs, request/controller races and
preference failures, plus offline Android fixtures for JSON parsing, preference
persistence, menu/UI states, large text and both languages. Any live GitHub check is
separate from deterministic tests. Run formatting, Lint, compilation, JVM tests and
applicable Android checks, then record actual results in a testing document.

The update page separates channel settings, release status/actions and note preview.
The back arrow stays in the fixed header. Expanding notes opens a body reader with a fixed
collapse action; collapse or Back returns to the summary's retained scroll position.
The reader choice survives recreation and resets when the release result changes.
Markdown rendering and the reader live in separate small files rather than adding
parsing or scrolling duties to the update controller.

Actual results and remaining limits are recorded in the
[update-check verification](../testing/UPDATE_CHECK_2026-11-09_ZH.md).

## 2026-12-09 Update (1.4.0): In-app verified download and installation

For compatible official upgrades (`release.isNewerThan(installed)` and
`UpdateCompatibility.MATCHING_INSTALL`), **Check for updates** now supports
downloading and installing the official GitHub Release APK directly inside the app
while preserving the browser download and release-page fallbacks:

- **Download boundary:** `UpdateApkDownloader` streams the APK from the verified
  GitHub release asset URL over `isTrustedUpdateRedirect` hosts only (max 5
  redirects, 128 MiB cap, 15-minute budget) into app-private `cacheDir/updates/`
  using `Accept-Encoding: identity`. Each attempt owns its temporary file, and
  cache reads, publication and cleanup are serialized. A verified cached
  `<sha256>.apk` can be reused. Known download sizes are checked against available
  space with an 8 MiB reserve, and disk-full errors have a dedicated UI state.
- **Verification before install:** Before staging a `PackageInstaller` session,
  the downloaded APK must match the `BUILDINFO.json` SHA-256 digest and pass
  `PackageManager` archive verification (`OFFICIAL_APPLICATION_ID`, exact
  `versionCode`, and exact signing-certificate SHA-256 equality with both
  `BUILDINFO.json` and the installed app).
- **Permission and process recovery.** `REQUEST_INSTALL_PACKAGES` lets users
  grant permission through Android Settings. The app process owns the installation
  controller, and an atomic `pending-install.json` in private cache records the
  verified release metadata and session ID. Returning after process death rechecks
  the cached APK digest, package, version code and signers before resuming a pending
  permission flow. Explicit cancellation removes the pending record.
- **System installation.** The controller registers the session before commit.
  An explicit mutable `PendingIntent` delivers status to a non-exported broadcast
  receiver. Only a resumed update page opens the Android confirmation UI. Session
  reconciliation on resume recovers when Android no longer has a session and the
  terminal result is missing. The user can cancel a pending session, and retrying
  a canceled installation can reuse the validated APK.
- **Cache lifetime.** The package-replacement receiver and startup/page-entry
  checks clean installed or invalid APKs and abandoned temporary files. Returning
  to the page can show an in-progress update, and channel changes and rechecks are
  disabled while it runs. Browser download is available before download, during
  download and after failure.
- **Unchanged boundaries:** Checks and downloads remain strictly user-initiated
  with no background polling or silent installation. Incompatible installs
  (`DIFFERENT_INSTALL` or `ANDROID_TOO_OLD`) never use the in-app installer and
  never suggest uninstalling or clearing user data.

The Android 15 emulator acceptance used a development-signed 1.4.0 APK (19) and
an isolated same-signer test upgrade (20). Reopening the page after granting
permission and ending the app process resumed confirmation from cache. Canceling
kept a single update activity and a reusable APK. Confirming the retry installed
version 20 and cleared both the APK and the pending record.
