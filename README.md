# TS3 Mobile

[![Android CI](https://github.com/monet4070/ts3-mobile/actions/workflows/android.yml/badge.svg?branch=main)](https://github.com/monet4070/ts3-mobile/actions/workflows/android.yml)
[![Latest release](https://img.shields.io/github/v/release/monet4070/ts3-mobile?label=release)](https://github.com/monet4070/ts3-mobile/releases/latest)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

[简体中文](README_ZH.md) · [Download APK](https://github.com/monet4070/ts3-mobile/releases/latest) · [1.5.0 Release Notes](docs/release/1.5.0/RELEASE_NOTES.md) · [Documentation](docs/README.md) · [Report a problem](https://github.com/monet4070/ts3-mobile/issues)

**Use TeamSpeak 3 on Android: join voice channels, exchange messages & images, talk over other apps with floating PTT, manage channel files, and save your usual servers.**

> **Current version: 1.5.0 (versionCode 20, Android 8.0+)**
> Compared with 1.4.0 (code 19), 1.5.0 adds **channel chat image sending & bounded same-server inline image previews**, **member info cards, desktop-style group icons, channel descriptions, talk power requests & optional admin quick actions**, **up to 9 extra local identities with bookmark binding, offline security level upgrades & encrypted `.ts3mbkm` bookmark backups**, **the refreshed Stage UI with customizable channel headers, in-app language switching, Quick Settings Tile & settings search**, and **faster voice entry & channel voice confirmation**.
> **Note:** After 1.5.0, regular updates will slow down to focus on stability—GitHub [Issues](https://github.com/monet4070/ts3-mobile/issues) and [Pull Requests](https://github.com/monet4070/ts3-mobile/pulls) are warmly welcome.
> See the [1.5.0 Release Notes](docs/release/1.5.0/RELEASE_NOTES.md), [Changelog](CHANGELOG.md), and [Installation & Upgrades](docs/INSTALLATION.md#english) (public APK downloads follow actual assets published on [GitHub Releases](https://github.com/monet4070/ts3-mobile/releases)).

## Contents

[What's new in 1.5.0](#whats-new-in-150-vs-140) · [Interface tour](#interface-tour) · [Features](#features) · [Installation](#installation) · [First use](#first-use) · [Interface controls](#interface-controls) · [Voice and audio](#voice-and-audio) · [Channels and users](#channels-and-users) · [Chat and pokes](#chat-and-pokes) · [Files and attachments](#files-and-attachments) · [Server bookmarks](#server-bookmarks) · [Away, background and handoff](#away-background-and-handoff) · [Settings and More menu](#settings-and-the-more-menu) · [Identity backup and restore](#identity-backup-and-restore) · [Offline audio diagnostics](#offline-audio-diagnostics) · [Privacy and limits](#data-privacy-and-limits) · [FAQ](#frequently-asked-questions) · [Build and contribute](#build-and-contribute)

---

## What's new in 1.5.0 (vs 1.4.0)

### Channel chat images, member info, group icons & optional moderation

- **Channel chat image sending & inline previews:** Send EXIF-stripped images (<4 MiB) directly in channel chat via desktop-compatible `ts3file://` links (strictly disabled in private chat), and preview same-server image attachments in memory (default **Wi-Fi only**, external links never auto-fetched), plus channel image previews, folder creation, and confirmed file deletion.
- **Member info, group icons, talk power & optional admin actions:** Long-press any member for a full Member info card, view aligned desktop-style built-in and custom group icons, read channel descriptions, request talk power, and optionally enable drag-to-move, Move to channel, Grant/Revoke talk power, Kick, and Create temporary channel in **Settings → Channels and chat**.

### Extra identities, Stage UI, customization & responsiveness

- **Extra identity profiles, security upgrades & encrypted `.ts3mbkm` backups:** Create up to 9 extra local identities in a separate Keystore-encrypted vault and bind bookmarks to specific identities; upgrade identity security levels offline; export and import passphrase-encrypted `.ts3mbkm` bookmark backups.
- **Stage UI, language switcher, Quick Settings Tile & voice hardening:** Warm-paper and terracotta palette with 4 panoramic header illustrations and local custom photo cropping, in-app English/Chinese switching, Quick Settings Tile, searchable Settings, faster voice entry via async group loading, channel voice confirmation, lower background wakeups, and a one-time 1.5.0 community notice with feedback links in **Settings → About and updates**.

> Full list in [1.5.0 Release Notes](docs/release/1.5.0/RELEASE_NOTES.md) and [CHANGELOG.md](CHANGELOG.md). Previous 1.4.0 notes remain in [1.4.0 Release Notes](docs/release/1.4.0/RELEASE_NOTES.md).

---

## Interface tour

| Stage connection home | Connected channels, welcome banner & voice capsule |
| :---: | :---: |
| ![1.5.0 Stage connection home screen with Orbital Echo artwork, cached own avatar, warm-paper sheet, Paste invite, and Recent servers](docs/images/1.5.0/en/connection.png) | ![1.5.0 connected channel tree with panoramic header, custom member avatars, server welcome banner, and floating voice capsule](docs/images/1.5.0/en/channels.png) |

| Channel chat & inline image preview | Member info card | Channel files & image preview |
| :---: | :---: | :---: |
| ![1.5.0 channel chat showing a bounded same-server inline image preview and the image-send composer button](docs/images/1.5.0/en/channel-chat.png) | ![1.5.0 Member info dialog showing client version, online time, server/channel groups, and local listening volume](docs/images/1.5.0/en/member-details.png) | ![1.5.0 channel files dialog with New folder, image preview eye icon, delete action, and Upload file](docs/images/1.5.0/en/channel-files.png) |

| Stage appearance customization | Settings overview & search |
| :---: | :---: |
| ![1.5.0 Appearance screen with live channel preview, Light/Dark/System cards, and 4 built-in panoramic backgrounds](docs/images/1.5.0/en/stage-appearance.png) | ![1.5.0 Settings overview with search icon, Channels and chat toggles, and encrypted bookmark backup](docs/images/1.5.0/en/settings.png) |

> Captured from the published **TS3 Mobile 1.5.0 (versionCode 20)** release APK on a clean Android 15 emulator with synthetic data only and no microphone capture: connected screens were captured against an isolated local loopback demo TeamSpeak server (`voice.example.com`, microphone set to Off), while connection home, Settings, and Appearance were captured offline. See the [screenshot index](docs/images/README.md) for all 1.5.0 bilingual screens plus archived 1.4.0 audio/PTT/diagnostics galleries.

TS3 Mobile is an open-source, unofficial client featuring a refreshed warm-paper & terracotta Stage UI,
customizable panoramic channel headers, English and Simplified Chinese (switchable in-app). Connect
directly to your TeamSpeak server; there is no project account to register.

## Features

| What you want to do | What the app provides |
| --- | --- |
| Talk with teammates | Push-to-talk, continuous, volume gate, and Off; adaptive floating voice capsule, input gain, RNNoise, device AEC, inline local mic test, and channel voice confirmation |
| Talk over another app | Connected floating PTT (Standard/Minimal styles, edge snapping, idle opacity, live speaker strip, notification recall, optional auto-show) and Quick Settings Tile |
| Customize look & language | Warm-paper Stage UI, Light/Dark/System themes, 4 panoramic channel headers + local custom photo crop, 3 default avatar styles, Reduce motion, and in-app English/Chinese switcher |
| Browse channels & inspect members | Hierarchical channel tree, desktop-style & custom group icons, spacer dividers, channel descriptions, talk power requests, server welcome banner, long-press Member info, and optional admin quick actions |
| Send text & channel images | Channel/private chat, direct channel image sending (EXIF-stripped `ts3file://`), bounded same-server inline image previews (default Wi-Fi only), BBCode, and opt-in encrypted local chat history |
| Manage channel files & avatars | Upload/download up to 20 MiB, preview channel images (EXIF-aware), create folders, confirmed delete, save chat attachments, and upload/clear your avatar |
| Invite & poke teammates | Open, paste, or share server/channel invites with pre-connect preview; member-list poke with optional reason and privacy-first background notifications |
| Manage identities & bookmarks | Primary identity + up to 9 extra local identities, offline security level upgrade, up to 50 bookmarks with per-bookmark identity binding, offline channel lists, and encrypted `.ts3mbak` / `.ts3mbkm` backups |
| Control listening & audio devices | Separate mic/playback selection, Stability-first/Balanced profiles, classic English voice cues & haptics, priority speaker ducking, persistent per-user volumes, and Bluetooth safeguards |
| Listen while watching or playing | Voice shares media volume without taking audio focus or switching Android into call mode |
| Step away, switch networks & diagnose | Away status, network-handoff preservation, reconnect recovery, searchable Settings & on-demand Feature help, and redacted offline diagnostics JSON export |
| Keep data local | Separately Keystore-encrypted vaults excluded from Android backup; no ads, analytics SDK, or project relay |

## Installation

For checksum commands, signing compatibility, and safe in-place upgrades, see [Installation & Upgrades](docs/INSTALLATION.md#english). Do not substitute a Debug or QA package for a release update.

1. Open [GitHub Releases](https://github.com/monet4070/ts3-mobile/releases) and read the version's release notes.
2. Download the release APK (`ts3-mobile-<version>-release.apk`) from **Assets**. Source code ZIP/TAR archives are not installers.
3. Compare its SHA-256 with `SHA256SUMS.txt` and `BUILDINFO.json` from the same release, then install through a trusted browser or file manager.
4. Allow installation from that source if Android asks. The app never checks for or installs updates automatically.

### In-app update check

Open **More options → Settings → About and updates → Check for updates**. Stable releases are the default; **Include prereleases** is an optional, remembered choice. Release notes render Markdown in your device language with a six-line preview and a fixed **Show less** action in the full reader. For compatible official upgrades, **Download & install** downloads the official GitHub Release APK in-app, verifies its `BUILDINFO.json` SHA-256 digest and signing certificates, and opens Android's system installer for confirmation (with a browser download fallback). Checks and downloads run only when you initiate them—there is no background polling or silent installation. Updates compare Android `versionCode`, including same-name repair releases.

### Requirements and upgrade safety

- **Requirements:** **Android 8.0 (API 26)+**. The universal APK includes `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`. Installability does not imply physical testing on every device; see [Compatibility & Validation](docs/COMPATIBILITY.md#english).
- **Keep the existing app when upgrading:** In-place updates require the same application ID (`io.github.ts3mobile.app`) and compatible signing. Disconnect first before installing. **Do not uninstall or clear storage** to fix an install conflict—that deletes your local TeamSpeak identity, bookmarks, form memory, and local chat history. Export a verified backup under [Identity backup and restore](#identity-backup-and-restore) first.
- Separate `TS3 Mobile UI` or QA test packages keep independent data and do not migrate into the release app.

## First use

Open **More options → Settings → Help and support → Feature help** at any time for offline guides and highlighted controls covering setup, invites, floating PTT, files, and troubleshooting. Help never opens automatically on launch.

### Get the connection details

Ask the server administrator for its address, **voice port**, and any password. You do not need ServerQuery credentials. First use generates a local TeamSpeak identity; your nickname is a display name, not that identity.

| Field | What to enter |
| --- | --- |
| Server address | Hostname or address, for example `voice.example.com` (example only, not a live server) |
| Port | Usually `9987`; use the administrator's configured voice port |
| Nickname | Your display name, 3–30 characters |
| Server password | Leave empty if none is required; the eye icon shows/hides input |

### Make your first call

1. Fill the form and press the orange **Connect** button. Wait for **Connected**.
2. On **Channels**, tap a row to expand members; **double-tap the channel row** (or tap **Join**) to enter. Protected channels ask for their separate channel password.
3. Select **Hold** in the microphone controls, allow microphone access if requested, then hold **Push to talk** while speaking.
4. Release to stop talking. Choose **Off** for listening only. Playback mute prevents hearing others and is separate from turning your microphone off.
5. Finish with **Disconnect** beside the server, or use the connection notification's action.

> Server and channel passwords are separate. If connecting fails, verify the voice port, network, and permissions before retrying; follow connection-limit wait guidance rather than repeatedly retrying a refused identity.

### Join or share an invite

Open a TeamSpeak invite link or tap **Paste invite** on the connection page. TS3 previews the server and channel before you confirm, and never disconnects an active session or connects automatically. While connected, use **More options → Share invite** to share the current server or channel—passwords and identity data are never included.

## Interface controls

| Area | What it is for |
| --- | --- |
| Top app bar | Connection status; top-right ellipsis opens **More options** |
| Disconnected form | Server parameters, saved servers, Paste invite, and Connect; recent successful endpoints appear when available |
| Connected server card | Server name, channel/online counts, and **Disconnect** |
| Audio row below the card | Left to right: audio route, channel/user search, Away, playback mute |
| Channels / Users / Chat tabs | Channel tree, user list, and text conversations; Chat shows an unread badge |
| Microphone controls | Mode selection, push-to-talk, live status, and a quick input-volume shortcut |

Icon reference: **headphones + arrow** selects a route; **magnifier** searches; **coffee cup + clock** opens Away; **speaker** controls listening; the member's **hand icon** opens Poke; a user's **sliders icon** expands their playback volume.

Tabs scroll horizontally on narrow/large-text layouts, and microphone modes collapse into a menu when space is tight. Opening the chat keyboard compacts the layout while keeping the composer and voice controls; switching tabs or focusing text input releases push-to-talk to avoid accidental transmission.

## Voice and audio

Use **More options → Settings → Listening and output** to choose **Stability first (default)** or **Balanced**. Stability first tolerates more late packets in exchange for a small extra delay; existing saved choices are never overwritten. Changing profiles resets incoming playback immediately without disconnecting or changing microphone settings.

The collapsible **Audio devices in use** panel on that page separately reports selected output, confirmed actual output (distinguishing Bluetooth media A2DP, Bluetooth call SCO, and Bluetooth LE Audio), actual recording input, and system microphone mute state—an idle microphone is never reported as muted.

### Choose a microphone mode

| Mode | Capture and transmission | Useful for |
| --- | --- | --- |
| Off | Stops capture and discards buffered audio; listening stays available | Listening only or stopping capture completely |
| Hold / push-to-talk | Captures and sends while the button is held | First-time use, noisy rooms, precise control |
| Always on (continuous) | Captures and sends continuously | Ongoing speech, preferably with headphones |
| Gate / volume gate | Captures continuously; sends above threshold with short onset/tail buffers | Automatic transmission based on voice level |

**In the 1.5.0 development build**, the microphone waits for server confirmation of your channel. If someone moves you or a channel restore fails, check the channel name before resuming continuous or gated speech. See [Microphone modes](docs/USER_GUIDE.md#microphone-modes).

**A quiet gate still uses the microphone.** Listening is not Off; choose **Off** to stop capture completely. With the chat keyboard open, the compact voice bar's mic-off icon stops capture directly.

Per-user volume and mute are remembered across sessions by default for up to 200 stable TeamSpeak UIDs in Android Keystore-encrypted storage. Turn off remembering in **Listening and output**, or clear the saved overrides there or in **Local data**. An audible priority speaker in your channel lowers other voices by about 10 dB. The switch is in **Listening and output**.

Under **Settings → Sound cues and haptics**, choose sound with haptics, haptics only, or off, switch between **Classic English voice** (built-in offline female announcements + crisp PTT mic clicks) and **Compact short tones**, and preview individual event categories. Pending Bluetooth routing and Bluetooth safety mute allow haptics only.

### Use floating PTT

Floating PTT settings offer edge snapping, independent portrait and landscape positions, and a 35%–100% idle opacity preview. The expanded overlay can mute or resume listening in one tap. During Bluetooth safety mute, it prompts you to check the route.

While joined to a channel, open **More options → Settings → Floating PTT**, grant **Display over other apps**, and tap **Show PTT** (or recall it from the active connection notification):

- **Overlay styles:** Choose **Standard overlay** (default; displays one active speaker's nickname when collapsed) or **Minimal overlay** (two-icon collapsed style).
- **Controls:** Drag the left area to move the overlay, or tap it to expand a compact fixed-height row showing up to three active speakers (`+N` overflow) and microphone mode switches. Only **Hold** mode transmits when pressing the right-hand target; in other modes that target only shows live microphone status.
- **Auto-show:** Enable **Auto-show when leaving the app** (off by default) to display the overlay when going Home or using Back on the main screen (Android 12+) while joined to a channel with the microphone idle. Showing or recalling the overlay never starts recording or changes active capture.
- **Safety stops & recovery:** Idle listening keeps the overlay visible in the same session and channel while enforcing the 60-second press and 5-minute continuous/gate caps. Screen lock hides the overlay and stops capture, restoring on unlock (degrading to **Listen only · Tap to restore talk** after 10 minutes locked, revocation, or reconnect). Leaving the channel or returning to the app ends floating capture, and an active local microphone test blocks concurrent floating capture.

### Adjust input and output

Tap the **microphone icon in the voice controls** for a quick vertical input-volume slider. Use **More options → Settings → Microphone settings** for input gain (0–200%), RNNoise, device echo cancellation, and the live gate threshold. Saved tuning survives restarts and disconnects; opening either control never starts capture.

Choose **Test microphone** on that page for a local level and gate check offline or while connected (set microphone mode to **Off** first when connected). The local test stops after 30 seconds and never sends or saves audio—unlike **Hold to talk**, which transmits to the current channel.

By default, TS3 voice mixes with videos, music, and games without taking audio focus or switching Android into call mode, using media volume and per-user controls. Available Bluetooth media headsets are selected at session start and on hot-plug, with automatic microphone preferring the phone mic to preserve media quality. To pick a specific microphone or use a Bluetooth headset mic, open **More options → Settings → Listening and output** or **Microphone settings** (supports separate **LE Audio headset microphone** / **Bluetooth LE Audio** output when available, or an explicit **Bluetooth call (use headset microphone)** playback choice; classic call mode may lower audio quality, is never auto-selected or persisted, and releases when switching back or disconnecting). Device removal or Bluetooth route fallback (including unnotified auto-route fallbacks) triggers a listening safety mute to prevent speaker output; confirm the route and unmute manually after reconnecting. Bluetooth first-utterance protection gives a waking Bluetooth output extra time before rebuilding the track without delaying already-ready outputs. Prefer headphones if speaker echo occurs.

## Channels and users

### Browse, join and search

- **Tap a channel row:** Expand/collapse its direct members and see talking, input-muted, and output-muted states.
- **Double-tap (or tap Join):** Request to join. Locked channels prompt for their password; server permissions apply.
- **Tap the magnifier:** Search loaded channel names, topics, and nicknames locally, then join a channel or a user's current channel.

Search covers only the current server snapshot and never reveals permission-hidden data. Channel details and server administration are not provided.

### Control one user's audio and preview avatars

On **Users**, another member's row provides a down-arrow menu, speaker, sliders, and tappable avatar tile:

| Action | Where and what it does |
| --- | --- |
| Private message / Poke | Open the down-arrow menu and choose the action |
| Per-user mute | Toggle that user's speaker icon; leaves others audible |
| Per-user volume | Open sliders and adjust playback from 0–200% (perceptual curve below 100%) |
| Preview avatar / icon | Tap an available avatar in the Users list or a displayed custom channel icon |

Per-user mute and volume affect local playback. Stable UID settings can be remembered across sessions. Avatars and icons are cached in memory for the current session only.

## Chat and pokes

### Channel chat, private messages and local chat history

1. Open **Chat**, enter text at the bottom, and send to the current channel.
2. For private text, open a user's down-arrow menu → **Send private message**.
3. Tap the conversation title/arrow at the top of Chat to switch between the channel and open private chats.
4. Chat renders basic TeamSpeak BBCode (bold, italic, code, and explicit HTTP(S) links); long-press to copy original raw text, and review external destinations before opening links.
5. Reading older messages keeps your scroll position; use the new-message button to jump to the latest. The trash icon in a private chat closes it and clears its in-memory messages and draft after confirmation.

Each conversation keeps its own draft, unread count, and scroll position. Status distinguishes sending, server-accepted, rejected, and unknown (**server acceptance is not a read receipt**; unknown sends are never retried automatically). Input is capped at 1,024 UTF-8 bytes.

Background private messages use the dedicated **Private message alerts** channel with a generic summary (no sender or body) and never mark messages read on tap; manage system settings via **More options → Settings → Background and notifications**.

- **Opt-in local chat history:** **More options → Settings → Local data** keeps local chat history off by default. When enabled, it saves eligible new text in a separately encrypted local archive (newest 7 days, max 500 messages / 512 KiB encoded total). Use **Browse saved messages** offline to read the current identity's records, or delete one conversation or all records. It never backfills older messages, archives drafts/pokes/passwords/attachment contents, or syncs to the cloud.

### Poke a member

Tap the hand icon beside a channel member or choose **Poke** in their user menu. Verify the recipient, enter an optional reason (up to 100 UTF-8 bytes), and confirm. Opening the dialog does not send; submitting keeps your current tab and shows brief feedback.

Foreground pokes display an in-app notice; background/locked pokes use the dedicated **Poke alerts** channel with generic text (no sender or reason). Returning to the app displays any retained pending notice.

## Files and attachments

- **Channel files:** Join a channel and open **More options → Channel files**. Browse folders, select a file to download, or tap **Upload file** to choose a local file up to 20 MiB. Replacing an existing file requires confirmation.
- **Same-server chat attachments:** Tap a supported attachment in chat and confirm **Download attachment**.
- **Verify and save:** Downloads are limited to **20 MiB per file** and always come from the currently connected server. After verifying the exact byte length, choose **Save verified file…** to pick a destination in Android's file picker. Verified downloads survive screen recreation; if a destination write may be incomplete, TS3 warns you and lets you retry to a different file.
- **My avatar:** Choose **More options → My avatar**. Choose an image, review the square crop, and upload it, or remove your current avatar.
- **Permissions:** Server permissions and quotas govern uploads and downloads. Reopen the browser if you change channels or reconnect.

See [User Guide — Files and server images](docs/USER_GUIDE.md#files-and-server-images) for step-by-step instructions.

## Server bookmarks

![TS3 Mobile 1.4.0 in English: saved servers and the Edit bookmark dialog (synthetic sample data)](docs/images/1.4.0/en/bookmarks-and-editor.png)

In the 1.5.0 development build, tap a row under **Bookmarks** to fill the form, then tap **Connect** when ready. **Recent** fills only the address and port. Use **Manage** to remove a recent entry.

Open **Bookmarks → All bookmarks** or **More options → Server bookmarks** for the full list. Each card shows the name, address and nickname. **Connect now** requires an idle session. The top-right menu contains the other actions.

| Goal | Action |
| --- | --- |
| Add a usual server | **Add bookmark** at the bottom (or **Save current connection** while connected) → name and fields → Save |
| Connect directly | **Connect now** on its card (disconnect an active session first) |
| Review parameters first | Card menu → **Fill form** (replaces form values without connecting) |
| Change / remove | Card menu → **Edit** / **Delete** (deletion requires confirmation) |
| Channels and passwords | Editor → **More settings** → default channel ID, offline channel list, and opt-in passwords |

- New entries prefill the current address, port, and nickname **without copying the form password**; up to 50 bookmarks are stored in a separate encrypted vault.
- **Credential isolation:** Editing a bookmark's host or port clears the old default channel and both saved passwords from the draft; editing or clearing only the default channel clears only its password. Canceling keeps the original bookmark; disabling **Save passwords** clears only that bookmark's passwords, not the separate connection form.
- **Offline channel lists:** When editing a bookmark matching the current connection, open **More settings** → **Save channel list for offline use** (up to 100 channels per endpoint, max 6 endpoints), then use **Browse saved channels** offline or forget the list.

## Away, background and handoff

- **Away status:** Tap the coffee-cup/clock icon → select **Away** with an optional message → **Apply status**. Warm emphasis appears after server confirmation. Away never stops voice capture or listening; use the microphone controls when stepping away.
- **Wi-Fi ↔ mobile data handoff:** Home, switching apps, and screen lock preserve the active session. During brief default-network drops (up to 8 seconds unless explicitly blocked), TS3 keeps the original session and audio while tolerating transient UDP routing errors and probes the server on the returning network; if the original session responds, it continues without reconnecting (voice may briefly pause). Otherwise normal recovery runs, including a single 60-second deferred retry when a confirmed network switch hits a clone-limit (`521`) refusal.
- **Background and notifications:** Incoming speech temporarily keeps the CPU awake during a connection. Open **More options → Settings → Background and notifications** to review the unified battery/notification health conclusion card, open Android settings, and optionally enable **CPU awake** during quiet periods. Android and device battery policies still apply.
- **Clean disconnect:** The connection notification offers **Mute listening**, **Resume listening**, **Show PTT**, and **Disconnect**. Always disconnect via the app or notification rather than swiping the task away; if you hit an identity connection-limit refusal, wait at least 60 seconds before manually retrying.

## Settings and the More menu

**More options** keeps session actions close at hand: **Share invite**, **Away and status**, **Find channels and users**, **Channel files** (when in a channel), **My avatar** (when connected), and **Server bookmarks**. Opening **Settings** from the same menu never disconnects you from the server or channel:

| Settings section | What it contains |
| --- | --- |
| Voice and audio | **Listening and output**, **Microphone settings**, **Floating PTT** (with Quick Settings tile pinning), **Sound cues and haptics** |
| Channels and chat | **Admin quick actions** (off by default), **Chat image auto-preview** (default **Wi-Fi only**), and **Local chat history** |
| Identity, backup and keep-alive | **Identity and backups** (primary identity, offline security-level upgrade, extra local identities), **Bookmark backup** (`.ts3mbkm`), and **Background and notifications** |
| Appearance and language (inline) | Theme cards (**Light**, **Dark**, **Follow system**), **Channel background and avatars** (built-in illustrations, custom photo crop, default avatars, Reduce motion), and **App language** (**System** / **简体中文** / **English**) |
| Help and support | **Feature help** (searchable), **Diagnostics**, and **About and updates** |

Use the search button in Settings to jump directly to common controls. Language defaults to Android's system/app locale and can also be switched directly inside Settings.

## Identity backup and restore

Open **More options → Settings → Identity and backups** to back up or migrate your local TeamSpeak identity using TS3 Mobile's passphrase-encrypted `.ts3mbak` format (opening this screen never creates an identity or connects, and disables screenshots/recents previews):

1. **Create encrypted backup:** Disconnect from the server first, choose **Create encrypted backup**, set and confirm a 12–1,024-character passphrase, and pick a save location. TS3 closes, reopens, authenticates, and verifies exact identity match before reporting **Backup saved and verified**. If verification fails, retry to a new file. **Keep the passphrase separately—it cannot be recovered.**
2. **Restore from backup:** While disconnected, choose **Restore from backup**, enter the passphrase, pick your `.ts3mbak` file, review the current vs proposed UID, security level, and permission impact, then confirm **Use this identity**. Preflight or cancellation never replaces your identity or auto-connects.
3. **Local rollback:** **Restore previous identity** appears only when a local verified rollback copy exists (tied to the installation key; not a substitute for an external backup).
4. **Safety boundaries:** Identity backups exclude bookmarks and connection forms. Storage corruption or a missing Keystore key reports an explicit error and preserves original data without silently creating a new identity; keep the original installation and restore your verified external backup on a fresh install. Standard release builds keep desktop TS3 `.ini` import disabled (available only as a separate Debug/opt-in QA preview).

## Offline audio diagnostics

When investigating weak-network drops or Bluetooth issues without USB, open **More options → Settings → Diagnostics**:

1. Listen under the conditions that reproduce the issue; tap **Mark interruption** when you hear a dropout.
2. Disconnect cleanly afterward and choose **Copy** or **Save file** to export a redacted JSON report (persisted records remain exportable after reopening the app).
3. Up to 120 samples (normally ~10 minutes) and 64 events are kept for each of the last three audio sessions, including receive/playback counters, redacted protocol timing buckets, and coarse route/network types—**no audio, server address, password, identity, or participant names are recorded**.

If you are connected but cannot hear speech, check Diagnostics for repeated packet
read errors or an unsupported codec. Expand the counters to see separate totals.
Playback supports Opus Voice and Opus Music.

See [User Guide — Offline audio diagnostics](docs/USER_GUIDE.md#offline-audio-diagnostics) for details.

## Data privacy and limits

| Content | Lifetime and handling |
| --- | --- |
| TeamSpeak identity | Encrypted locally with Android Keystore; uninstall/clear-data removes it and may lose identity-bound permissions |
| Connection form | Address, port, nickname, and server password encrypted separately (including unsent edits); never auto-connects; excluded from backup |
| Recent endpoints | Up to 10 successful endpoints; deleting history never clears bookmarks or the form |
| Bookmarks & offline channels | Separate encrypted storage with opt-in passwords and credential isolation; no cross-package migration |
| Messages & drafts | Live chat stays in service memory (up to 20 chats sharing 500 messages / 2 MiB); opt-in local chat history is off by default and separately encrypted |
| Voice & diagnostics | No voice archive; diagnostics leave only when you explicitly copy, save, or share |

No ads, analytics SDK, or automatic project crash backend. Read [Privacy](PRIVACY.md) for complete details.

**Current limits:** One active server at a time. Chat attachments and channel files transfer only over the active server connection. Whisper, full server-group/permission editing, and multi-server tabs remain out of scope (lightweight optional moderation actions are off by default in **Settings → Channels and chat**). Tested device and Android coverage is recorded in [Compatibility & Validation](docs/COMPATIBILITY.md#english).

## Frequently asked questions

| Symptom | Check first |
| --- | --- |
| Others cannot hear you | Microphone mode, mic permission, channel talk permission, and gate threshold |
| No output or wrong device | Playback/per-user mute, user gain, Android media volume, and selected route; confirm route and manually unmute after Bluetooth loss |
| Quiet gate shows a mic indicator | Expected continuous capture; choose **Off** to stop completely |
| Floating PTT does not auto-show | Grant overlay permission and enable **Auto-show when leaving the app** in **Settings → Floating PTT**; join a channel with mic idle (Back gesture requires Android 12+), or tap **Show PTT** in the notification |
| No incoming poke alert | Notification permission, app notifications, **Poke alerts** channel, DND, and background policy |
| Chat gone after restart | Live chat resets; if you opted in under **Settings → Channels and chat**, browse saved new messages there |
| Bookmark passwords cleared after editing | Expected 1.3.0 credential isolation when changing host, port, or channel; re-enter passwords for the new target |
| APK conflicts with existing app | Compare package ID and signing certificate; keep current data and avoid immediate uninstall |

See [Troubleshooting](docs/TROUBLESHOOTING.md) and the [User Guide](docs/USER_GUIDE.md). For unresolved problems, follow [Support](SUPPORT.md#english) to open an [issue](https://github.com/monet4070/ts3-mobile/issues) with version, device, steps, and sanitized diagnostics (never post real servers, passwords, identities, or participant data). Report security vulnerabilities [privately](SECURITY.md).

## Build and contribute

The [proposed roadmap after 1.5.0 (Chinese)](docs/plans/ROADMAP_AFTER_1_5_ZH.md) covers mobile voice recovery, identity migration and faster access to favorite channels.

Use **JDK 17**, **Android SDK Platform 35**, **Build Tools 35.0.0**, **NDK 27.0.12077973**, and **CMake 3.22.1**. Set your SDK path using [local.properties.example](local.properties.example), then run:

```sh
./gradlew quality :ts3-protocol:test :audio-opus:testDebugUnitTest :audio-opus:lintDebug :app:testDebugUnitTest :app:lintDebug :app:lintRelease :app:assembleDebug :app:assembleRelease
```

Default builds use [ts3mobile-1-voice.3](https://github.com/monet4070/ts3j/releases/tag/ts3mobile-1-voice.3) from `libs/ts3j`. The library delivers each recognized legacy Opus segment to the voice listener. See [source verification](CONTRIBUTING.md#verify-the-bundled-ts3j-dependency).

With repository write access, run [Build APK (Manual)](.github/workflows/build-apk.yml) to build from source without a local Android SDK. Other users can enable Actions and run it in their own fork. The workflow skips emulator tests, verifies the pinned `ts3j` source by default, and produces an aligned unsigned Release or a Debug APK with checksums. Public builds can also have provenance attestations. These APKs are for testing and cannot upgrade an official installation.

For official releases with attestations, [verify the release workflow, tag, reviewed commit and APK signing certificate](docs/release/PUBLISHING.md#verify-release).

Use `gradlew.bat` on Windows. See [Contributing](CONTRIBUTING.md), [Architecture](ARCHITECTURE.md), [Releases](docs/release/README.md), and [Support](SUPPORT.md#english). Release assembly and production signing/publication are separate steps.

Built on [ts3j](https://github.com/Manevolent/ts3j), licensed under [Apache-2.0](LICENSE) with [third-party notices](THIRD_PARTY_NOTICES.md). Not affiliated with, endorsed by, or sponsored by TeamSpeak Systems GmbH. Follow the [Code of Conduct](CODE_OF_CONDUCT.md) when contributing.

### Acknowledgments

- Thanks to [@polleyr](https://github.com/polleyr) for [server-password authentication](https://github.com/monet4070/ts3-mobile/pull/1) and English localization.
- Thanks to [@kadon-dev](https://github.com/kadon-dev) for the [original Car Mode implementation](https://github.com/monet4070/ts3-mobile/pull/38), including push-to-talk controls and the live speaker display, and for helping diagnose [voice issues with older TeamSpeak clients](https://github.com/monet4070/ts3-mobile/issues/36).

Thanks to the [LINUX DO](https://linux.do/) community for its open-source sharing spirit and for providing developers with a platform for technical exchange and open-source project showcases. / 感谢 [LINUX DO](https://linux.do/) 社区的开源分享精神，以及为开发者提供的技术交流与开源项目展示平台。
