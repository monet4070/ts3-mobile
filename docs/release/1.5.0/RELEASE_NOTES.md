# TS3 Mobile 1.5.0 Release Notes

**versionCode 20 · Requires Android 8.0 (API 26)+ · Compared with 1.4.0 (versionCode 19)**

[简体中文](RELEASE_NOTES_ZH.md) · [User Guide](../../USER_GUIDE.md) · [Install & Upgrade](../../INSTALLATION.md#english) · [Compatibility](../../COMPATIBILITY.md#english) · [Two-Endpoint Acceptance](../../testing/PHYSICAL_TWO_ENDPOINT_ACCEPTANCE_1.5.0_2026-12-12_ZH.md) · [Roadmap after 1.5.0 (ZH)](../../plans/ROADMAP_AFTER_1_5_ZH.md)

TS3 Mobile 1.5.0 is a major release built on 1.4.0. It introduces **channel chat image sending & bounded same-server inline image previews**, **member info cards, desktop-style group icons & optional admin quick actions**, **extra local identity profiles with bookmark binding, offline identity security level upgrades & encrypted `.ts3mbkm` bookmark backups**, **channel descriptions, talk power requests & channel file management**, **a refreshed Stage UI with customizable channel headers, in-app language switching, Quick Settings Tile & settings search**, and **session responsiveness & channel voice protection**.

> **Maintenance cadence note:** After 1.5.0, regular updates will slow down to focus on stability and targeted fixes. Bug reports (Issues) and Pull Requests on GitHub are warmly welcomed — you can reach them anytime from **Settings → About and updates**.

---

## Highlights & Improvements Since 1.4.0

### Channel Chat Images & Bounded Inline Previews ([ADR-0048](../../decisions/0048-chat-images-moderation-groups-and-profiles.md))

- **Send images directly in channel chat:** Pick an image in channel chat to auto-rotate by EXIF, strip EXIF metadata, compress under 4 MiB, upload to the current channel's file area, and post a desktop-compatible `ts3file://` link without overwriting typed drafts. Strictly disabled in private chat so private images are never uploaded to public channel storage.
- **Bounded same-server inline previews:** Automatically previews same-server `ts3file://` images in memory up to 4 MiB (default **Wi-Fi only**, configurable to Always / Wi-Fi only / Manual in **Settings → Channels and chat**). External URLs are never auto-fetched. Tap any preview to inspect full-size with verified save.
- **Channel file management & image viewer:** Added channel image preview (EXIF-aware), folder creation, and confirmed file/folder deletion with operation-specific error feedback.

### Member Info, Group Icons, Talk Power & Optional Admin Actions ([ADR-0048](../../decisions/0048-chat-images-moderation-groups-and-profiles.md))

- **Rich Member info & desktop-style badges:** Long-press any member in the channel tree to view avatar, region flag, client version/platform, online time, server/channel groups, and local volume/mute controls (while preserving single-tap avatar volume controls). Built-in badges and custom server/channel group icons align cleanly in channel rows, alongside root spacer dividers, active talker highlights, and a collapsible server welcome banner.
- **Channel descriptions & talk power requests:** View read-only channel descriptions and request or withdraw talk power in moderated channels from the session menu.
- **Optional admin quick actions (Off by default):** Enable in **Settings → Channels and chat** to unlock long-press drag-to-move in the channel tree, Move to channel… and Grant/Revoke talk power inside Member info, confirmed Kick from channel/server (with optional reason), and Create temporary channel.

### Extra Identities, Offline Security Level Upgrade & Encrypted Bookmark Backups ([ADR-0047](../../decisions/0047-identity-security-level-improvement.md), [ADR-0048](../../decisions/0048-chat-images-moderation-groups-and-profiles.md))

- **Extra identity profiles & bookmark binding:** Keep your default primary identity untouched and create, rename, or delete up to 9 extra named local identities in a separate Android Keystore-encrypted vault (`ts3_identity_profiles`). Bind any server bookmark to a chosen identity (v1/v2 backward-compatible; fails closed if a bound profile is deleted).
- **Offline identity security level upgrade:** Improve your identity security level locally on device with progress feedback and explicit prompts before leaving an in-progress upgrade.
- **Encrypted `.ts3mbkm` bookmark backups:** Export and import server bookmarks protected with a user passphrase, with optional password inclusion and local-credential preservation when importing password-free backups.

### Refreshed Stage UI, Customization, Language Switcher & Quick Settings Tile

- **Warm-paper Stage UI & customizable appearance:** Updated warm-paper and terracotta palette with serif headings, 4 built-in panoramic channel-header illustrations plus solid charcoal and local metadata-stripped custom photo cropping (`noBackupFilesDir`), 3 default avatar styles, a Reduce motion toggle, adaptive floating voice capsule (large-text reflow + distinct *Getting ready* vs *Transmitting* states), and a global stop-microphone bar across Settings and sheets.
- **In-app language switcher, Quick Settings Tile & Settings search:** Switch between System / English / Simplified Chinese in Settings without changing phone language; pin a Quick Settings Tile to check/toggle session status; jump directly to any setting via Settings search.
- **One-time 1.5.0 community notice & feedback links:** Displays a single, local-only, fail-closed notice on first idle launcher launch explaining the post-1.5.0 cadence and linking to GitHub Issues and Pull Requests, plus persistent **Report an issue or idea** links in **Settings → About and updates**.

### Session Responsiveness & Channel Voice Hardening ([ADR-0049](../../decisions/0049-channel-voice-and-command-admission.md))

- **Faster voice entry & bounded command admission:** Optional group list queries run asynchronously after channel subscription so incoming speech arrives immediately. `SessionCommandTurn` enforces single-depth command submission so queued commands never stall incoming voice callbacks and unblock promptly on disconnect.
- **Channel confirmation & lower idle wakeups:** Pauses continuous/gated transmission until target channel placement is confirmed, coalesces burst snapshot refreshes, moves notification updates off the session lock, prioritizes manual image uploads/previews over background auto-thumbnails, and cuts idle 1 Hz diagnostic broadcasts while locked/backgrounded. Standard release builds remain pinned to `ts3mobile-1`.

---

## Upgrading from 1.4.0

- **In-place upgrade:** Official builds keep application ID `io.github.ts3mobile.app` and the historical community signing certificate (`e2391024…`) for direct upgrades from 1.4.0 (code 19) or earlier signed releases to 1.5.0 (code 20). On 1.4.0, you can use **Settings → About and updates → Check for updates** to download, verify, and install directly.
- **Before installing:** Disconnect cleanly from the server first. **Do not uninstall or clear app storage**, or your local TeamSpeak identities, bookmarks, saved per-user volumes, and chat history will be lost. Verify SHA-256 against `SHA256SUMS.txt` and `BUILDINFO.json` (see [Installation & Upgrades](../../INSTALLATION.md#english)).

## Verification Status & Known Limits

- **Known server-forwarding window on forced admin moves:** As recorded in the [two-endpoint physical verification](../../testing/PHYSICAL_TWO_ENDPOINT_ACCEPTANCE_1.5.0_2026-12-12_ZH.md), when an administrator forcibly moves a speaking client to another channel, the server may route already in-flight UDP voice frames to the new channel before the move notification reaches the client. TS3 Mobile halts new capture immediately upon receiving the move event and requires manual resume in the confirmed channel, but cannot prevent already in-flight packets from reaching the server.
- Automated JVM tests, ktlint, Android Debug/Release Lint, Python tooling & backup-rule checks, Android 15 emulator UI tests, and signed-APK gates (`apksigner` v2/v3 continuity, 16 KiB `zipalign`, 4-ABI `aapt`, `libopus 1.6.1` JNI round-trip smoke) all passed on the final signed 1.5.0 APK. Desktop `.ini` import and QA/benchmark menus remain excluded from standard release builds.
