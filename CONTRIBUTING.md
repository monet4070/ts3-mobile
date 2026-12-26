# Contributing

Thanks for helping improve TS3 Mobile. This is a community-maintained client;
changes should preserve connection stability, bounded audio latency, and user
control over microphone transmission.

User documentation starts at the [README](README.md). The
[release index](docs/release/README.md) records the published stable version,
candidate status, artifact/signature requirements and open acceptance items.
Do not mark a release or a device-matrix row passed merely because docs are ready.
For 1.3.0 and later changes, keep the English and Simplified Chinese README, user guides,
troubleshooting, privacy notes, and release notes in sync whenever behavior changes.
Keep public download links pointed at published GitHub Releases; the
[1.3.0 verification status](docs/release/CANDIDATE_STATUS_2026-11-25.md) separates CI
results from signed-device coverage.

## Before opening a change

- Search existing issues and pull requests.
- Use an issue for behavior changes that need design agreement.
- Never include server passwords, identity files, real server addresses,
  participant information, local SDK paths, APKs, keystores, or signing keys.
- Keep changes focused and follow the existing Kotlin and Compose style.
- New protocol and audio behavior should include focused tests where practical.

## Repository and platform checks

The privacy gate checks tracked and non-ignored untracked text, including Unicode
paths and Apple project settings. Binary plists are excluded. A read failure
fails the check and reports the path without the file contents.
The Rust workflow also builds the SwiftUI app for the arm64 simulator after
testing the Swift package. Simulator launch and device checks remain separate.
See the [iOS build guide](ios/README.md) for the local commands.

## Local checks

Use JDK 17 and the Android/NDK versions listed in the README. Before submitting
a pull request, run the environment check first:

```powershell
.\tools\check-build-environment.ps1
```

Then run:

```powershell
.\gradlew.bat quality :ts3-protocol:test :audio-opus:testDebugUnitTest :audio-opus:lintDebug :app:testDebugUnitTest :app:lintDebug :app:lintRelease :app:assembleDebug :app:assembleRelease
```

After changes to identity handling, dependencies or shrinker rules, also run the
offline regression against the actual minified APK on a booted Android emulator:

```powershell
.\tools\check-release-identity.ps1 -DeviceSerial emulator-5554
```

This requires PowerShell 7 and `ANDROID_HOME`/`ANDROID_SDK_ROOT`, or an explicit
`-SdkRoot` argument. Select the serial from `adb devices`; `-ApkPath` can select
another APK. The Java probe in `app/src/releaseSmokeTest` is compiled separately
and runs via ART `app_process`, without installing the app or contacting a server.
Keep it outside the production build so test references cannot hide R8 mistakes.
CI runs this check on API 35. A successful release build alone cannot validate
reflective constructors; see the [issue #3 report](docs/testing/ISSUE_3_RELEASE_IDENTITY_FIX.md).

### Verify the bundled TS3j dependency

Gradle checks the bundled release against the [source lock](tools/ts3j-source.lock.json)
and verifies the JAR and POM hashes in the `libs/ts3j` manifest. The maintained
fork includes voice compatibility. Keep patch 0008 for historical rebuilds only.
For independent verification, use JDK 17, a fresh output directory and a checkout
of [the maintained fork](https://github.com/monet4070/ts3j) containing the pinned commit.
Add `--offline` when all four
verified dependencies are in the Gradle cache.

```sh
python3 tools/build-ts3j-from-source.py --fork /path/to/ts3j --out build/ts3j-verify --verify-bundled
./gradlew -Pts3jSourceRepository="$PWD/build/ts3j-verify" :ts3-protocol:test --rerun :app:assembleRelease --no-build-cache
python3 tools/check-release-codec.py --device emulator-5554 --check-voice
```

The last command sends synthetic Opus through the minified APK's UDP reader,
checks 2–4 segment voice callbacks across sequence wrap and exercises the packaged JNI codec. CI runs this and the identity smoke
on both Release builds. Save the first APK before the next build overwrites the output.
See [TS3j patch maintenance](tools/ts3j-patches/README.md) for QA overrides and updates.

### Manual cloud APK builds and attested releases

[Build APK (Manual)](.github/workflows/build-apk.yml) requires write access. You can
enable Actions on your own fork. The workflow skips emulator tests and verifies the
pinned `ts3j` source by default. It produces an aligned unsigned Release or a Debug APK
and checksums. Public manual builds can carry their own provenance attestations.

[Release APK (Attested Draft)](.github/workflows/release.yml) accepts protected version
tags only. Configure the `release` environment with the four signing secrets and the
maintainer's `TS3_MAPPING_AGE_RECIPIENT` public key. CI verifies the remote tag against
the checkout before signing and again before upload. Only the encrypted R8 mapping
is retained as a workflow artifact. Existing drafts must match the requested channel.

Local builds and CI use [the same packager](tools/package_release.py). It requires a
matching local tag at HEAD, checks the aligned APK before signing and verifies the
signed package and certificate before delivering the APK, `BUILDINFO.json` and
`SHA256SUMS.txt`. Follow the [publishing guide](docs/release/PUBLISHING.md) for setup
and [release verification](docs/release/PUBLISHING.md#verify-release) before publication.

The repository quality gate also checks Kotlin formatting across all modules:

```powershell
.\gradlew.bat quality
```

For an acceptance record, force the test tasks to execute instead of counting
older XML from an `UP-TO-DATE` or `FROM-CACHE` task as a fresh run:

```sh
./gradlew --no-daemon --max-workers=2 --no-build-cache --rerun-tasks quality :ts3-protocol:test :audio-opus:testDebugUnitTest :app:testDebugUnitTest
```

Save the command, task outcomes and copied result XML alongside source/configuration
SHA-256 manifests taken before and after the run. A later source change invalidates
that acceptance record; distinguish reused Android/Release evidence explicitly.

Before publishing a branch, run the privacy-safe repository scan:

```powershell
.\tools\check-repository-privacy.ps1
```

Documentation-only changes should validate local links/anchors, issue-template
YAML, examples, whitespace and the privacy scan. Attribute reused application
test evidence to its dated record; do not present it as a new run. GitHub CI skips
the paths listed in its documentation-only filters. Publishing uses the exact
reviewed source commit and final signed APK, as described in the release pack.

Keep independent features and fixes in separate, buildable commits with their
regressions. Land each slice through CI before stacking unrelated work on it.

Use `.\gradlew.bat ktlintFormat` only for a focused formatting change, then
review the complete diff before committing it.

On a disposable Android emulator, run the same discovery-based suites used by
CI (no TeamSpeak server or credentials are required):

```sh
./gradlew :audio-opus:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.notAnnotation=io.github.ts3mobile.audio.opus.ManualInstrumentation
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.notAnnotation=io.github.ts3mobile.app.ManualInstrumentation
```

New instrumented regressions are discovered automatically. Mark a class or
method `ManualInstrumentation` only when it requires a dedicated fixture,
experiment, hardware/timing run or system-policy preparation. Dedicated probe
commands select their own classes without the exclusion; for example the
identity crash harness still runs separately in CI.

Notification tests that publish a card clear and wait for their own ID before
and after execution. Join background observers before another test reuses the
ID. Pass `awaitServiceShutdown = true` to `withOfflineConnectedSession` when
the fixture owns the last service binding. Leave it off when an activity
remains bound. Restore any changed global state (DND, IME, overlay or
accessibility settings) even on failure. Tests that write through the real
connection settings vault restore the original value or absence through the
same DataStore; do not delete open DataStore files. Run tests that revoke runtime
permissions or modify persistent channel policy on a dedicated, freshly
prepared emulator: revocation can terminate the app and instrumentation.

Compose can become idle before background storage work completes. Wait for the
history fixture to finish loading before testing opt-in, and use `awaitUploadText`
for upload feedback that depends on document metadata or file staging.

The preview tests write PNGs into the app's external `ui-previews` directory.
CI also runs the main-tab chat navigation, channel/private chat, bookmark
editor/list and microphone preference workflows alongside microphone/playback
checks. Pull requests into `main` and stacked `codex/**` branches receive the
same checks. JUnit,
Android test and lint XML reports plus emulator startup logs are retained for
seven days, including failed runs. These offline tests use synthetic data;
never add live identities, messages or device dumps to artifact paths.
Check both palettes, Chinese text and large text before changing shared UI tokens.

Participant-mute regression uses the offline `ParticipantMuteMeasurementTest`
and `ParticipantMuteIsolationTest` audio classes. They feed synthetic native Opus
into a fake output, without recording or a server. CI preserves only the extracted
synthetic measurement JSON, not full device logs. The production output still
retires; these metrics do not establish audible HAL gaps. See
[B1.2 evidence](docs/testing/IMPROVEMENT_B12_2026-11-07_ZH.md).

Appearance regressions use `AppearanceScreenTest` and `AppearanceActivityTest`.
`GateControlLayoutTest`, `ChatBubbleLayoutTest` and `SearchResultLayoutTest`
check the shared gate scale (including RTL), message alignment and search-row
hierarchy with synthetic inputs. CI includes all three; screenshots remain local.
`SearchResultLayoutTest` sets the query without focusing the field so the
keyboard cannot resize the list during measurement. `SelectedFeaturesTest`
covers typing the query, submitting it from the keyboard and joining the channel.
`InputDialogImeTest` enables the emulator software keyboard temporarily, waits
for stable insets and checks actions against the actual visible window frame;
it restores the prior keyboard preference. It records no audio and uses no server.
See [D1 checks](docs/testing/IMPROVEMENT_D1_2026-11-07_ZH.md).

Changes to native audio or device interaction should also be tested on a
physical device. Describe the tested device, Android version, audio route, and
result without exposing private server details.
For background voice or saved endpoint changes, also follow
[the background acceptance checklist](docs/testing/BACKGROUND_VOICE_ACCEPTANCE.md).

### Offline playback regression

For the staged audio-quality upgrade, see the
[A0/A1 execution record](docs/testing/AUDIO_A0_A1_2026-10-24.md) and
[A2 gain/limiting checks](docs/testing/AUDIO_A2_2026-10-24.md).
With JDK 17 and `ANDROID_HOME` configured, macOS/Linux can use:

```sh
./gradlew quality :ts3-protocol:test :audio-opus:testDebugUnitTest :audio-opus:lintDebug :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
./gradlew :audio-opus:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=io.github.ts3mobile.audio.opus.OpusAudioPlayerFocusTest,io.github.ts3mobile.audio.opus.AudioDeviceRouterTest,io.github.ts3mobile.audio.opus.NativeOpusCodecTest,io.github.ts3mobile.audio.opus.NativeOpusCompatibilityTest,io.github.ts3mobile.audio.opus.NativeOpusReceiveTest,io.github.ts3mobile.audio.opus.NativeRnNoiseProcessorTest,io.github.ts3mobile.audio.opus.MicrophonePipelineTest,io.github.ts3mobile.audio.opus.NativeAudioLifecycleTest,io.github.ts3mobile.audio.opus.PlaybackLifecycleTest
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=io.github.ts3mobile.app.service.MicrophoneControllerTest,io.github.ts3mobile.app.ui.PlaybackFailureTest
```

The selected Android tests use synthetic PCM and local playback/routing only;
they exclude microphone-recording probes and require no server or credentials.
`MicrophoneControllerTest` constructs only a fake capture; it verifies foreground
type retention through blocked stop, shutdown after scope cancellation and quick
off/on. `PlaybackLifecycleTest` checks main-thread stop and output retirement;
`PlaybackFailureTest` verifies visible failure/recovery guidance. JNI concurrency
is covered by `NativeAudioLifecycleTest`.
JVM fixtures use virtual time, including the ten-minute receive/playback trace.

For a timing or routing fix, add a regression for the failing sequence and
confirm it fails before the fix. Model platform progress separately from the
worker clock. Exercise partial and zero reads or writes, progress after a missed
tick, a callback racing with the current generation, and failure during cleanup
when they affect the changed path. Assert the accepted samples, final state and
ownership of the Android resources. Record the emulator and physical-device
coverage with the exact QA build and playback option.

### Floating PTT release boundary

Standard Release includes the private connected PTT activity and Android overlay permission,
but must never include the Debug launcher alias or local recorder service. On a dedicated,
fresh emulator started with `-no-audio`, run `tools/check-floating-ptt-probe.py` after building
both APKs to check the manifest boundary and local capture lifecycle. Connected foreground,
notification recall and card layout use the synthetic-session Android tests instead. Use the
separate media QA build only for test packaging; it is not a published APK.
Run formatting separately before checks; do not run format and check tasks
together with Gradle parallel execution. These checks do not establish physical
audio quality, Bluetooth bandwidth or power consumption.

A4b adds seeded ten-minute loss/reorder/clock/stall simulations and real LBRR
fixtures. Parameters and conservative FEC eligibility are documented in the
[A4b record](docs/testing/AUDIO_A4B_2026-10-24.md). Fixed 60 ms receive buffering is
available through internal `ReceivePolicy(adaptive = false)` for comparison and
rebuild rollback; no persisted preference is added.

The [audio review repair plan](docs/plans/AUDIO_REVIEW_FIXES_2026-10-24_ZH.md)
covers bounded output recovery, immediate send invalidation with background
capture teardown, route generations and lifecycle regressions. Also run:

```sh
python3 -m unittest discover -s tools/tests -p 'test_audio_build_config.py'
```

Audio helper scripts read SDK/NDK/CMake choices from the Gradle files and the
production Opus version from `opus-source.cmake`. Missing or ambiguous tools
fail explicitly. The Release smoke checks the runtime codec version through JNI.
APM toolchain/source/options changes invalidate its Meson build fingerprint and
wipe/reconfigure the cache; an existing build directory is not proof of the chosen compiler.

### Optional APM experiment

The default application does not enable or package the APM prototype. For offline
development, use Python 3.9+, the documented NDK/CMake versions and JDK 17:

```sh
python3 tools/build-apm-experiment.py --sdk "$ANDROID_HOME"
./gradlew :audio-opus:connectedDebugAndroidTest -PapmExperimentRoot="$PWD/build/apm-experiment" -Pandroid.testInstrumentationRunnerArguments.class=io.github.ts3mobile.audio.opus.NativeApmExperimentTest
```

The script verifies pinned archives and extracted sources; Meson cannot download
additional dependencies. Native artifacts and all required notices stay under
the ignored build root. Preserve its `notices/` directory if sharing experiment
binaries. Do not enable the experiment on physical routes without validating
the source/effects policy and timestamp mapping. See [A3 evidence and remaining
integration](docs/testing/AUDIO_A3_2026-10-24.md). Run normal gates without the
`apmExperimentRoot` property to verify that default APKs exclude the optional library.

### Opus source and compatibility

Production builds use the official Opus 1.6.1 archive pinned in
`tools/opus-compat.lock.json`. CMake downloads and verifies it, falling back to
the recorded Xiph mirror. For offline use, supply
`-PopusSourceArchive=/absolute/path/opus-1.6.1.tar.gz`; this changes the archive
location, never the required SHA-256. No Prefab/Maven Opus package is needed.
Do not modify extracted sources under `.cxx`; change the lock/options and rebuild
when upgrading. Codec optimization remains enabled in Debug to preserve real-time behavior.

With Python 3.9+, a host C/C++ compiler, JDK 17 and the Android SDK configured:

```sh
python3 tools/check-opus-compat.py --sdk "$ANDROID_HOME"
./gradlew :audio-opus:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=io.github.ts3mobile.audio.opus.NativeOpusCompatibilityTest,io.github.ts3mobile.audio.opus.NativeOpusCodecTest
python3 tools/check-release-codec.py --device emulator-5554 --sdk "$ANDROID_HOME"
```

The host check validates 1.3.1/1.6.1 four-way codec combinations; Android uses the
same checked-in synthetic corpus through production JNI. Regenerate assets only
with an intentional reviewed `--write-fixtures` run. All four ABIs must build;
runtime evidence must name the ABI actually tested. See [A4a evidence](docs/testing/AUDIO_A4A_2026-10-24.md).

### In-place Debug and minified upgrade fixtures

`tools/check-upgrade-compat.py` seeds a fresh disposable emulator through the
installed baseline Debug app's actual identity, form and bookmark vaults, then
uses `adb install -r` to update without clearing data. It checks APK identity,
version and certificates before installation and refuses physical devices or
an emulator that already contains the app/probe. It never uninstalls an app to
make the check pass. Use a dedicated new AVD, not a personal session.

```sh
python3 tools/check-upgrade-compat.py --device emulator-5558 --sdk "$ANDROID_HOME" --baseline-apk /path/to/baseline-debug.apk --candidate-apk /path/to/candidate.apk
# For an A2+ baseline, also preserve four non-default microphone preferences:
python3 tools/check-upgrade-compat.py --device emulator-5558 --sdk "$ANDROID_HOME" --baseline-apk /path/to/a2-or-later-debug.apk --candidate-apk /path/to/candidate.apk --include-tuning
# Verify a staged update without deleting or reseeding its data between releases:
python3 tools/check-upgrade-compat.py --device emulator-5558 --baseline-apk /path/to/baseline-debug.apk --via-apk /path/to/hotfix.apk --candidate-apk /path/to/feature.apk --include-tuning
# With all Debug APKs, have the old app create a synthetic backup and preflight it in each update:
python3 tools/check-upgrade-compat.py --device emulator-5558 --baseline-apk /path/to/baseline-debug.apk --candidate-apk /path/to/feature-debug.apk --include-legacy-backup
python3 -m unittest discover -s tools/tests -p 'test_*.py'
```

The isolated Java/manifest under `app/src/upgradeSmokeTest` is compiled separately;
it does not enter production or keep classes alive for R8. Debug candidates are
verified through real vault reads. For minified candidates, the probe verifies
unchanged encrypted files, original-key AES-GCM challenges and application UID;
also inspect the actual app's form/bookmark UI and run the Release parsing probe.
Use copies signed with the standard Android development test key, never a
production key. A test-signed upgrade does not establish production signing or
real-user-data acceptance. Results and aggregate hashes remain under ignored
`build/upgrade-compat/`, without printing identity material or passwords.

## Pull requests

Explain the user-visible behavior, technical approach, tests performed, and
known limitations. By submitting a contribution, you represent that you have
the right to provide it under the repository's Apache License 2.0 and that any
third-party material is identified with its applicable license.

Create changes on a focused branch and open a pull request into `main`. Do not
force-push shared branches or merge directly into `main`. A change is ready to
merge only when formatting, affected unit/integration tests, Android Lint, the
debug build, security/privacy review, and documentation synchronization have
all passed. Physical-device evidence is required for audio routing, microphone,
foreground-service, and native codec behavior.

All contributors must follow [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md).


### Offline audio diagnostic regressions

Follow [ADR 0035](docs/decisions/0035-offline-audio-diagnostics.md). Keep observation callbacks free
of disk/network I/O, retain report/v2 fields, and validate bounded append/recovery and clipboard size.
The offline emulator gate includes `PlaybackDiagnosticsTest`, `OfflineAudioDiagnosticsTest` and
`OfflineDiagnosticsUiTest`; all use synthetic media/fake output or no frames and no live server.
Never run install/connected-test commands against a user's production package to bypass signatures.
Field listening results remain separate from telemetry and offline verification.
