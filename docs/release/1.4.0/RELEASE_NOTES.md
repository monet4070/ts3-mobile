# TS3 Mobile 1.4.0 Release Notes

**versionCode 19 · Requires Android 8.0 (API 26)+ · Compared with 1.3.1 (versionCode 18)**

[简体中文](RELEASE_NOTES_ZH.md) · [User Guide](../../USER_GUIDE.md) · [Install & Upgrade](../../INSTALLATION.md#english) · [Compatibility](../../COMPATIBILITY.md#english) · [Verification Status](../CANDIDATE_STATUS_2026-12-10.md)

TS3 Mobile 1.4.0 is a major feature and usability release built on 1.3.1. It introduces **channel file uploads & personal avatar management**, **in-app verified GitHub Release updates with system `PackageInstaller` installation**, **a redesigned task-first Settings architecture with an inline live microphone workbench**, **offline classic English voice cues & haptics**, **persistent per-user volume/mute**, **priority speaker ducking**, **floating PTT ergonomics**, and **localized in-app release notes**.

---

## Highlights & Improvements Since 1.3.1

### Channel File & Personal Avatar Uploads ([ADR-0046](../../decisions/0046-channel-file-and-avatar-uploads.md))

- **Channel file uploads (up to 20 MiB):** Upload local files directly into the current channel folder under **More options → Channel files** with live progress, filename confirmation when sanitization is needed, and overwrite confirmation when a file with the same name exists.
- **Safe overwrite & cancellation cleanup:** Overwriting an existing file stages to a temporary file in the same directory, verifies server byte count before replacing the original, preserves the original on cancellation/permission denial/transfer failure, and cleans up partial non-overwrite uploads on cancellation or failure.
- **My avatar:** Open **More options → My avatar** to pick an image via Android's picker, inspect the square crop preview, re-encode to JPEG (up to 180 KiB, stripping original EXIF metadata such as location), upload it, or clear your avatar display on the current server.
- **Rotation-safe uploads & pickers:** File and avatar selection plus active uploads and previews survive screen rotation via `UploadPickerViewModel`, while stale selections from a prior session or channel are discarded safely.

### In-App Verified Updates & Localized Release Notes ([ADR-0036](../../decisions/0036-manual-update-checks.md))

- **Direct in-app download, verification & install:** For compatible official upgrades (`io.github.ts3mobile.app` with matching signing certificates and higher `versionCode`), **Check for updates** now downloads the official GitHub Release APK directly inside the app with real-time progress and immediate cancellation, verifies the `BUILDINFO.json` SHA-256 digest plus `PackageManager` package ID, `versionCode`, and signing-certificate equality, requests Android's optional unknown-sources permission on demand, and invokes Android's system `PackageInstaller` for confirmation.
- **Process-owned resilience & cleanup:** An app-private non-exported broadcast receiver and process-owned coordinator prevent duplicate update Activities, resume installation automatically after unknown-sources permission restarts the process, reuse verified cached APKs after cancellation, detect insufficient free storage (`ENOSPC`), keep a **Download in browser** fallback available, and automatically clear installed/stale cached APKs after upgrade.
- **Localized in-app release notes & quiet Star callout:** **Check for updates** parses bilingual GitHub Release bodies (`<!-- lang:en -->` / `<!-- lang:zh -->` markers or bilingual headings, up to 16,000 characters) so previews and full notes default to the device language with an in-reader `English` / `简体中文` switcher. Adds a local-only, zero-analytics GitHub Star prompt after repeated clean voice sessions (capped at 2 reminders with 14-day snooze and permanent opt-out) plus a quiet Star card at the bottom of **Check for updates**.

### Redesigned Settings & Task-First Usability ([ADR-0043](../../decisions/0043-settings-information-architecture.md))

- **Streamlined Settings Overview:** Reorganized into **Voice and audio**, **Reliability, identity and data**, inline **Appearance** miniature-preview theme cards (one-tap switching, responsive to large text), **Help and support**, and an inline **About and updates** card, with a conditional top attention banner and live status badges.
- **All-in-one Microphone workbench:** Upgraded **Microphone settings** with an inline live local microphone test (adjust gain, gate threshold, and RNNoise in real time without a modal dialog), mic mode selector, input device selector, 100% gain reset, and confirmed defaults reset.
- **Task-first subpages:** **Listening and output** puts output devices with icons first; **Floating PTT** pins the live preview at the top and hoists missing-permission prompts; **Background and notifications** unifies battery and notification checks behind a single health conclusion card; **Local data** consolidates local chat history and saved per-user audio; **Identity and backups** surfaces a copyable UID and live backup-passphrase validation; **Feature help** adds search and direct jump; **Diagnostics** collapses 12 low-level connection counters by default.

### Voice Cues, Persistent Per-User Audio, Priority Ducking & Floating PTT Ergonomics

- **Classic English voice cues, earcons & haptics ([ADR-0045](../../decisions/0045-earcons-and-haptic-feedback.md)):** Added **Settings → Voice and audio → Sound cues and haptics** with **Sound + haptics**, **Haptics only**, and **Off** modes, selectable **Classic English voice** (built-in offline Apache-2.0 Ogg/Opus female announcements + crisp PTT mic clicks) and **Compact short tones**, media-stream playback without taking audio focus, per-event toggles with in-page preview, and a strict privacy gate suppressing speaker audio whenever playback mute, Bluetooth safety mute, or an unconfirmed Bluetooth route is active.
- **Persistent per-user volume & mute ([ADR-0044](../../decisions/0044-persistent-participant-audio.md)):** Remembers per-participant volume (0–200%) and mute overrides locally by opaque stable TeamSpeak UID (up to 200 LRU entries, encrypted with a dedicated Android Keystore key, excluded from backup and transfer), with a toggle and confirmed **Reset saved volumes** action in **Listening and output** and **Local data**.
- **Priority speaker ducking:** Maps TeamSpeak `client_is_priority_speaker` in `ts3-protocol` and smoothly attenuates non-priority speakers by ~10 dB (20 ms attack, 300 ms hold, 150 ms release) while a priority speaker talks (on by default, toggleable in **Listening and output**).
- **Floating PTT ergonomics:** Adds edge snapping with independent portrait/landscape position memory, an idle opacity slider (35%–100%), and an expanded one-tap listening mute/unmute button (disabled while Bluetooth safety mute requires route verification).

---

## Upgrading from 1.3.1

- **In-place upgrade:** Official builds keep application ID `io.github.ts3mobile.app` and the public signing certificate (`e2391024…`) for upgrading directly from 1.3.1 (code 18) or earlier signed releases to 1.4.0 (code 19). Note that 1.3.1 itself still uses browser download to fetch 1.4.0; in-app verified installation takes effect from 1.4.0 onward.
- **Before installing:** Disconnect cleanly from the server first. **Do not uninstall or clear app storage**, or your local TeamSpeak identity, bookmarks, connection form, saved per-user volumes, and local chat history will be lost. See [Installation & Upgrades](../../INSTALLATION.md#english) for SHA-256 verification steps.

## Verification Status & Known Limits

- Automated coverage, live local TeamSpeak 3.13.7 upload/overwrite/avatar fixture tests, Android 15 emulator UI/audio/in-app-update verification, and remaining physical-device gates are recorded honestly in [1.4.0 Verification Record](../CANDIDATE_STATUS_2026-12-10.md) and [Compatibility & Validation](../../COMPATIBILITY.md#english).
- Channel file uploads and downloads remain bounded at 20 MiB per file and governed by server permissions; desktop `.ini` import, the Debug local recorder lab, and the audio comparison QA menu remain excluded from standard release builds.
