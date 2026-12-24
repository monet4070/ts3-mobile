# TS3 Mobile 1.6.0 Release Notes

**versionCode 21 · Requires Android 8.0 (API 26)+ · Compared with 1.5.0 (versionCode 20)**

[简体中文](RELEASE_NOTES_ZH.md) · [User Guide](../../USER_GUIDE.md) · [Install & Upgrade](../../INSTALLATION.md#english) · [Compatibility](../../COMPATIBILITY.md#english) · [Publishing & Attestation](../PUBLISHING.md)

TS3 Mobile 1.6.0 builds on 1.5.0 with a dedicated **Car Mode (C+)** interface, **hardened Bluetooth safety-mute and in-session playback recovery**, **legacy client Opus voice compatibility and bundle unpacking (`ts3mobile-1-voice.3`)**, and **attested GitHub Actions release builds**.

---

## Highlights & Improvements Since 1.5.0

### Dedicated Car Mode (C+)

- **Focused in-car voice screen:** Open **Car mode** from the session menu for a high-contrast, large-target PTT pad with explicit **Tap to toggle** and **Hold to talk** control, active/last speaker telemetry, quick channel switching, and a landscape-friendly channel password dialog.
- **Landscape dual-column with side swap:** Wide landscape displays use a 48:52 split layout that lets you swap the info panel and PTT pad between left and right sides; compact screens keep channel details and the talk pad simultaneously visible.
- **Strict transmission & touch guards:** The talk pad only turns red after the service confirms active transmission, guards against accidental multi-touch and primary finger lift, releases temporary presses on channel move/focus loss/navigation, and awaits initial service binding on rotation or system recreation so Car Mode does not bounce back to the channel list.

### Bluetooth Output Protection, In-Session Playback Recovery & Network Handoff

- **Verified route checks before playback resume:** Before lifting a safety mute, the audio router re-checks the active session snapshot and live audio route under lock, verifies exact Bluetooth port IDs for manually chosen outputs, and re-verifies protected routes before every write so stale confirmations after disconnect/reconnect cannot leak audio to the phone speaker. Notifications, Quick Settings tiles, and floating PTT never bypass safety-mute confirmation.
- **Direct recovery inside Channels, Users, and Chat:** After a safety mute, pick an output device and confirm playback directly from Channels, Users, Chat, or Car Mode. Selecting **System automatic** explicitly warns that Android may route to the built-in speaker, and resuming playback never starts the microphone.
- **Clearer network handoff status:** Check live connection, listening, and microphone status directly from the voice controls during network switches; after reconnecting, if your channel changed, the app flags the current channel before you speak.

### Legacy Client Voice Compatibility & Bundle Unpacking (`#36`, `ts3mobile-1-voice.3`)

- **Legacy `0x10` / `0x40` voice packet support & error isolation:** Ships `ts3j` `ts3mobile-1-voice.3` (rebuilt and verified from pinned source) to unpack legacy `0x10` equal-width Opus Voice bundles (`N = 2..4` with first-segment sequence anchoring) with atomic fallback to single-frame prefix correction, targeting both PTT start rattle and choppy continuous speech from legacy clients.
- **Resilient voice receiver & diagnostics:** Single unreadable `VOICE` / `VOICE_WHISPER` datagrams are isolated without tearing down the session, legal empty end-of-stream markers no longer inflate error counters, corrupt single Opus frames recover without resetting the talker pipeline, and **Settings → Diagnostics** surfaces privacy-safe voice reception warnings and counters.

### Attested Releases & Stability Fixes

- **GitHub Artifact Attestation:** Starting with 1.6.0, official release APKs, `BUILDINFO.json`, and `SHA256SUMS.txt` are built, verified, and signed inside a protected GitHub Actions environment with SLSA build provenance attestations (`gh attestation verify`).
- **Chat image preview snapshot fix:** Publishes inline image preview state reliably on the main Compose snapshot.

---

## Upgrading from 1.5.0

- **In-place upgrade:** Official builds keep application ID `io.github.ts3mobile.app` and the historical community signing certificate (`e2391024…`) for direct upgrades from 1.5.0 (code 20) or earlier signed releases to 1.6.0 (code 21). On 1.4.0+, open **Settings → About and updates → Check for updates** to download, verify, and install directly inside the app.
- **Before installing:** Disconnect cleanly from the server first. **Do not uninstall or clear app storage**, or your local identities, bookmarks, saved per-user volumes, and chat history will be lost. Verify downloads against `SHA256SUMS.txt`, `BUILDINFO.json`, and GitHub build provenance (see [Installation & Upgrades](../../INSTALLATION.md#english) and [Publishing & Verification](../PUBLISHING.md#verify-release)).

## Verification Status & Known Limits

- Automated JVM unit tests, `ktlint`, Android Release Lint, Python tooling & release-packager tests, `ts3j` `ts3mobile-1-voice.3` source-rebuild verification, Opus compatibility checks, and Android emulator regression tests (including Car Mode, playback recovery, narrow-screen layouts, and legacy Opus bundle fixtures) cover the 1.6.0 changes.
- **Pending field checks:** Live multi-device Bluetooth call-route switching, physical in-vehicle testing, and reporter field confirmation of the `voice.3` bundle fix on legacy clients remain tracked in [ISSUE_36_LEGACY_OPUS_ZH.md](../../testing/ISSUE_36_LEGACY_OPUS_ZH.md) and [PR #40](https://github.com/monet4070/ts3-mobile/pull/40).
