# User Guide

[简体中文](USER_GUIDE_ZH.md) · [1.4.0 Release Notes](release/1.4.0/RELEASE_NOTES.md) · [Install & Upgrade](INSTALLATION.md#english) · [Troubleshooting](TROUBLESHOOTING.md)

This guide covers **TS3 Mobile 1.4.0 (versionCode 19)**. See the [interface tour](../README.md#interface-tour) and [screenshot index](images/README.md) for UI captures, and the [releases index](release/README.md) for verification records.

## Contents

[Connect and invites](#connect-and-invites) · [Channels and members](#channels-and-members) · [Microphone and listening](#microphone-and-listening) · [Car mode](#car-mode) · [Floating PTT](#floating-ptt) · [Messages, private chats and pokes](#messages-private-chats-and-pokes) · [Files and server images](#files-and-server-images) · [Server bookmarks](#server-bookmarks) · [Away, background and network handoff](#away-background-and-network-handoff) · [Appearance and feature help](#appearance-and-feature-help) · [Updates and identity backups](#updates-and-identity-backups) · [Offline audio diagnostics](#offline-audio-diagnostics) · [Privacy and feedback](#privacy-and-feedback)

---

## Connect and invites

### Connection form

Enter a server address, voice port, 3–30 character nickname, and server password if required, then tap **Connect**. The standard voice port is `9987`; use the administrator's configured voice port rather than a ServerQuery port. A local TeamSpeak identity is generated on first use—no project account is required.

- The separately encrypted form remembers edits (including its server password) and prefills on the next launch without connecting automatically.
- **Recent** lists up to 10 successful connections. In the 1.5.0 development build, tap a row to fill the address and port or tap **Manage** to remove entries. Removing a row keeps the form and bookmarks intact.
- A matching bookmark name on a recent row or the Connect button is a label only. To load the saved nickname, password, identity and default channel, select the entry under **Bookmarks**. Review the form before tapping **Connect**.
- TS3 Mobile maintains one active server session at a time; disconnect cleanly before switching to another server.

### Open, paste, and share invites

Open a TeamSpeak invite link or tap **Paste invite** on the connection screen. TS3 shows the destination server and channel for confirmation without disconnecting an active session or connecting automatically; enter any required password yourself. While connected, use **More options → Share invite** to share the current server or channel—passwords and identity data are never included.

---

## Channels and members

- **Browse and join:** On **Channels**, tap a row to expand or collapse its direct members. **Double-tap the channel row** or tap its visible **Join** button (also exposed as an accessibility action) to enter. Locked channels open the channel-password dialog; replacing the connection or target channel invalidates pending joins.
- **Search:** Tap the magnifier in the audio row or open **More options → Find channels and users** to search loaded channel names, topics, and nicknames locally. Joining a user's channel re-checks their current location against the live session.
- **Scope:** The current channel is clearly marked. Channel detail screens, permission editors, and server administration are not provided.

---

## Microphone and listening

### Microphone modes

| Mode | Capture and transmission |
| --- | --- |
| Off | Stops capture and discards buffered audio; listening remains available |
| Hold / push-to-talk | Captures and sends while the talk button is held; stops on release |
| Always on (continuous) | Captures and sends continuously |
| Volume gate | Captures continuously (including silence); sends above the threshold with short onset (120 ms) and tail (300 ms) buffers |

Capture requires Android microphone permission. **A quiet volume gate is still actively capturing**; choose **Off** to stop capture completely.

**Channel protection in the 1.5.0 development build** keeps listening available while the server confirms your location after a bookmark, invite, channel change or reconnect. Release and press Hold again. Continuous and Gate resume on confirmed arrival, subject to the usual background restrictions.

If a move fails, confirmation is late or someone moves you elsewhere, continuous capture stays paused. You can try the intended channel again from the channel list. To speak where you are, check the name on the **Resume** button before tapping it. You can also choose **Mute microphone**. Speaking remains unavailable while your location is unknown.

### Microphone tuning and local microphone test

Tap the sliders icon on the right of the bottom voice bar for a quick vertical input-volume slider, or open **More options → Settings → Microphone settings** to configure **Input volume (0–200%)**, **RNNoise**, **Device echo cancellation (AEC)**, and the **Gate threshold**.

- Once saved, those four tuning preferences survive restarts and disconnects. Loading, saving, or restoring defaults never starts capture, and a new service always starts in **Hold** mode.
- The screen distinguishes loading, unsaved changes, saving, saved, and save errors. Releasing a slider or closing the screen triggers a save; retry on error or tap **Restore tuning defaults** (never affects identity, bookmarks, or form memory).
- **Local microphone test:** Use the inline **Test microphone** workbench directly on **Microphone settings** offline or while connected (set microphone mode to **Off** first when connected) to verify input hardware, live levels, gain, RNNoise, and gate triggers in real time without a modal dialog. The test stops after 30 seconds and **never encodes, transmits, or saves audio**.
- **Live input level & Hold to talk:** While capture is already active, the tuning screen shows the post-denoise/post-gain pre-limiter RMS (up to 10 updates/sec, never saved). The **Hold to talk** button uses normal PTT and **transmits to the current channel**; in Continuous or Gate mode, tap **Stop microphone** to end capture.

<img src="images/1.4.0/en/microphone-test.png" alt="1.4.0 Microphone settings workbench in English showing inline local mic test, mode selector, input device, and tuning controls" width="360">

### Playback profiles, routing, and Bluetooth safeguards

- **Voice playback profiles:** Under **More options → Settings → Listening and output**, switch live between **Stability first (default)** and **Balanced** (existing saved choices are preserved). Stability first buffers slightly longer to tolerate late packets; saving resets incoming playback immediately without disconnecting or restarting capture.
- **Audio devices in use:** The collapsible panel in **Listening and output**, separately reporting **Selected output**, **Confirmed actual output** (distinguishing Bluetooth media A2DP, Bluetooth call SCO, and Bluetooth LE Audio), **Actual recording input**, and **System microphone mute**. "Unknown" is never guessed from preferences, and "Not recording" is distinct from being muted.
- **Media mixing and Bluetooth protection:** By default, incoming voice mixes with videos, music, and games using Android media volume without taking audio focus or entering call mode. Available Bluetooth media headsets are selected at session start and hot-plug (using Android's standard `AudioTrack` profile with 8-second media keep-alive between utterances to reduce underruns), with automatic microphone preferring the phone mic. Bluetooth first-utterance protection gives a waking headset extra time before rebuilding the track without delaying ready outputs. Device removal or unexpected Bluetooth fallback (including unnotified auto-route fallbacks and warm keep-alive tracks) triggers a listening safety mute; confirm the route and unmute manually after reconnecting.
- **Resume playback after a safety mute (development build).** In **Channels**, **Users** or **Chat**, tap **Choose output**, select the device you want and tap **Resume playback**. If your headset is missing, close the panel and wait for it to reconnect. **Automatic** may use the phone speaker. You can choose **Keep muted** on the confirmation screen. Resuming playback will not turn on your microphone.
- **Choose devices:** Open **More options → Settings → Listening and output** (or **Microphone settings** for input) to select a physical microphone and playback device separately and verify the actual routes below. Built-in microphones are labeled by position when known (Bottom/Rear/Front/Top), identical labels are numbered, and raw device addresses are never shown. Automatic microphone prefers the phone mic with Bluetooth media playback; where supported, **LE Audio headset microphone** and **Bluetooth LE Audio** output can be selected separately without entering call mode. Device IDs are session-temporary and not persisted; unplugging a selected microphone returns to automatic, while Bluetooth output loss retains safety muting.
- **Bluetooth call (use headset microphone):** When Android exposes a classic Bluetooth communication device, you may manually pick **Bluetooth call (use headset microphone)** under Playback device to route both playback and recording through the headset (never auto-selected or persisted across sessions). TS3 waits for SCO playback without transmitting from a fallback microphone; classic call mode may reduce audio quality. Pick the regular Bluetooth output to restore media mode and your previous microphone choice; disconnecting or output failure releases the call route automatically.
- **Per-user controls:** In **Users**, mute an individual participant or adjust their playback volume from 0–200% (below 100% follows an approximate perceptual loudness curve—50% targets roughly half perceived loudness). Muting one participant preserves other users' valid unmixed audio and decoders (the shared output still retires, so a brief gap is possible). Listening mute and turning your microphone off are independent; prefer headphones if speaker echo occurs.

<img src="images/1.4.0/en/audio-devices.png" alt="1.4.0 Listening and output screen in English showing output devices, playback profile, priority speaker ducking, and saved volumes" width="360">

Per-user volume and mute are remembered across sessions by default for up to 200 stable TeamSpeak UIDs in Android Keystore-encrypted storage. Turn off remembering or clear the saved overrides in **Settings → Listening and output**. An audible priority speaker in your channel lowers other voices by about 10 dB. The switch is in **Listening and output**.

Under **Settings → Sound cues and haptics**, choose sound with haptics, haptics only, or off, switch between **Classic English voice** (built-in offline female announcements + crisp PTT mic clicks) and **Compact short tones**, and preview individual event categories. Pending Bluetooth routing and Bluetooth safety mute allow haptics only.

<img src="images/1.4.0/en/sound-cues.png" alt="1.4.0 Sound cues and haptics screen in English showing Classic English voice, Compact short tones, and event previews" width="360">

---

## Car mode

If reconnection places you in another channel or the network check is unverified, a separate notice shows the current channel even while you listen, mute playback or speak. Check the channel before using PTT. No extra confirmation is required.

**Development builds only.** While parked, connect to a server and open **More options → Car mode**. The screen stays awake while in the foreground. In landscape, choose **Swap** to move the talk pad closer to you. The pad stays at the bottom in portrait and returns to your chosen side in landscape.

- Tap once to start and again to stop. Use the trigger control in the top bar to switch to hold-to-talk. You can cancel while the microphone is starting. A red pad means transmission is confirmed. Use one finger to tap to start. When holding to talk, lifting the original finger or sliding it off the pad ends the press even if another finger remains on the pad.
- Tap the channel name to switch channels. Swapping sides, opening a picker, leaving the page or putting the app in the background ends a car-mode press. If the channel changes during a tap, lifting your finger won’t start transmission in the new channel. Check the channel and press again. A new press is also required after talk power is granted.
- Playback mute is independent of the microphone. If playback pauses after an output disconnects, select a device, check its name and choose **Resume playback**. Select again if the route changes.

## Floating PTT

Floating PTT settings offer edge snapping, independent portrait and landscape positions, and a 35%–100% idle opacity preview. The expanded overlay can mute or resume listening in one tap. During Bluetooth safety mute, it prompts you to check the route.

While joined to a channel, open **More options → Settings → Floating PTT** and grant Android's **Display over other apps** permission to speak and monitor active speakers over other apps:

<img src="images/1.4.0/en/floating-ptt.png" alt="1.4.0 Floating PTT settings in English showing pinned live preview, edge snapping, idle opacity slider, and permissions" width="360">

1. **Open and recall:** Show the overlay manually from Settings, recall it via **Show PTT** in the active connection notification, or enable **Auto-show when leaving the app** (off by default). With auto-show enabled, going Home or using Back on the main screen (Android 12+) while joined to a channel with the microphone idle automatically shows the overlay. **Showing or recalling the overlay never activates the microphone** or alters an active capture mode.
2. **Overlay styles:** Under **Overlay style**, pick **Standard overlay** (default; displays one active speaker's nickname when collapsed) or **Minimal overlay** (compact two-icon collapsed bar).
3. **Moving, speaker strip, and mode controls:** The left icon highlights when channel voice arrives. Drag it to move the overlay, or tap it to expand a fixed-height single strip showing up to three active speaker nicknames plus a `+N` overflow count (height stays constant when idle so mode buttons never shift) alongside microphone mode switches. Speaker indicators track received channel voice (excluding whispers) and clear about one second after the last frame.
4. **Talking, long idle visibility, and safety recovery:** Only **Hold** mode transmits when pressing the right-hand target and stops on release (60-second single-press cap). In Off, Continuous, and Gate modes, that target only shows live microphone status (distinguishing an open quiet gate from active transmission by color; Continuous and Gate stop after 5 minutes and release the microphone while keeping the overlay visible). Staying idle in the same session and channel no longer hides the overlay. Locking the screen hides the overlay and ends capture, restoring on unlock (degrading to **Listen only · Tap to restore talk** after 10 minutes locked, platform revocation, or real reconnect; **Reconnecting** appears while recovering). Leaving the channel or returning to the app ends floating capture, and an ongoing local microphone test blocks concurrent floating capture. Check **Settings → Floating PTT → Permissions** if notifications or the **TeamSpeak connection** channel are disabled.

> The local-only microphone recorder lab remains Debug-only and is not included in standard release builds.

---

## Messages, private chats and pokes

### Channel and private chat

- **Send and switch:** Use **Chat** for the current channel. In **Users**, open a member's menu → **Send private message** to start a private chat; tap the chat header to switch conversations. Closing a private chat clears its in-memory messages and draft after confirmation.
- **BBCode and external links:** Basic TeamSpeak BBCode (bold, italic, code, and explicit HTTP(S) links) is rendered without fetching link previews. Tapping a link shows the destination URL for confirmation first; long-press **Copy message** preserves the original raw text.
- **Reading position and delivery status:** Switching tabs preserves scroll position and follow intent—new messages never pull you away from older history (use the new-message button to jump back). Send outcomes separate sending, server-accepted, rejected, and unknown (**server acceptance is not a read receipt**; unknown sends are never retried automatically). Single messages are capped at 1,024 UTF-8 bytes; up to 20 live conversations share a 500-message / 2 MiB in-memory budget.
- **Background private-message alerts:** Ordinary private messages received in the background use the dedicated **Private message alerts** channel with a generic summary after a 2-second window (no sender or body) and silent subsequent updates. Tapping opens the chat or list without marking messages read. Manage Android settings via **More options → Settings → Background and notifications**.

### Channels, chat & local chat history (off by default)

Open **More options → Settings → Channels and chat** to configure optional admin quick actions, chat image auto-preview (**Always**, **Wi-Fi only** default, or **Manual**), or opt in to the bounded local chat archive:

<img src="images/1.4.0/en/local-chat-history.png" alt="1.4.0 Local data screen in English showing local chat history toggle, retention limits, and saved per-user volume management" width="360">

- Saves eligible new text messages (including while connected in the background) encrypted with a separate Android Keystore key, excluded from cloud backup and device transfer.
- Use **Browse saved messages** offline to read saved records per local identity (default primary identity and any extra identities on the device). On load or write, the archive automatically prunes entries older than 7 days or beyond 500 messages / 512 KiB encoded total.
- Delete individual saved conversations, clear all records, or turn the feature off and confirm deleting all saved records (never affects live chat or server copies). Does **not** backfill earlier messages, store drafts/pokes/unconfirmed sends/passwords/attachment contents, resend messages, or sync to the cloud.

### Poke a member

Tap the hand icon beside a channel member or choose **Poke** in their user menu. Check the recipient, enter an optional reason (up to 100 UTF-8 bytes), and confirm. Opening the dialog does not send; submitting keeps your active tab and shows brief feedback.

Foreground pokes show an in-app notice; background/locked pokes use the dedicated **Poke alerts** channel with generic text (no sender or reason). Returning to the app displays any retained pending notice.

---

## Files and server images

### Browse and save channel files & chat attachments

1. Join a channel and open **More options → Channel files** to browse and pick a file. For a supported same-server attachment in chat, tap **Download attachment** (only files on the currently connected server are allowed).
2. Wait for the download and exact byte-length verification to complete, then tap **Save verified file…** to pick a destination in Android's file picker. Verified downloads survive screen recreation; if TS3 warns that a destination write may be incomplete, inspect that file and retry to a different destination.
3. Downloads are capped at **20 MiB per file** and governed by server permissions. Reopen the file browser if you switch channels or reconnect.

### Upload a channel file

Open the destination folder in **More options → Channel files**, then tap **Upload file**. Select a file in Android's picker. If its name needs editing, the app shows a suggested name for you to confirm. Each file can be up to **20 MiB**, subject to server permissions and storage quotas. The browser refreshes after a successful upload. If a file with the same name exists, confirm **Replace** to overwrite it.

### Preview avatars and channel icons

Tap an available avatar in its leading tile on the **Users** list, or tap a displayed custom channel icon, to preview it. Channel member rows retain their voice indicators. Images are fetched from the connected server and cached in memory for the current session only.

### Change your avatar

Open **More options → My avatar**. Tap **Choose image**, review the centered crop, then tap **Upload avatar**. The app re-encodes it as a JPEG up to 180 KiB. **Remove avatar** clears its display on the current server. The server may retain an uploaded copy.

---

## Server bookmarks

![English bookmark list and editor in 1.4.0, with synthetic sample servers](images/1.4.0/en/bookmarks-and-editor.png)

The 1.5.0 connection screen shows the first three saved entries under **Bookmarks**. Open **Bookmarks → All bookmarks** (**Choose a saved server** in 1.4.0) or **More options → Server bookmarks** for the full list. The encrypted vault holds up to 50 entries. Each card offers **Connect now** when idle. Its **…** menu offers **Fill form**, **Edit** and **Delete** with confirmation.

- **Add or save current connection:** **Add bookmark** prefills address, port, and nickname from the form **without copying the form password**. While connected, **Save current connection** captures the active endpoint, nickname, and current channel even if you edited the form meanwhile.
- **Credential isolation:** Changing a bookmark's host or port clears the old default channel and both saved passwords from the draft. Changing or clearing only the default channel (including the numeric field) clears only the channel password while preserving the server password. Reverting the address does not restore cleared passwords; canceling the edit preserves the original bookmark. Disabling **Save passwords** clears only that bookmark's passwords, not the separate connection form.
- **Online channel picker & offline channel lists:** When a bookmark matches the active connection, **More settings** offers **Choose default channel**, **Use current channel**, and **Save channel list for offline use** (stores up to 100 channel IDs and paths per endpoint, up to 6 endpoints, separately encrypted with no credentials or messages). Use **Browse saved channels** offline to pick a default channel or forget the list.

---

## Away, background and network handoff

- **Away status:** Tap the coffee-cup/clock icon to set Away and an optional message; warm emphasis appears after server confirmation. Away never stops voice capture or listening.
- **Background and notifications:** Home, switching apps, and screen lock retain the session. Open **More options → Settings → Background and notifications** to inspect the unified battery and notification health conclusion card, open Android battery or channel settings, and optionally enable **CPU awake** (cannot override all OEM power policies). Background reconnect restores listening first; stopped capture resumes when returning to the app.

<img src="images/1.4.0/en/background-notifications.png" alt="1.4.0 Background and notifications screen in English showing unified health conclusion card, battery settings, and notification channels" width="360">
- **Connection recovery (development build).** Tap the notice above the voice controls in Channels, Users or Chat to check the connection, playback and microphone. During a connection check the original session stays open. After a reconnect, the app only reports a return when the server confirms the previous channel. If your channel changed, tap **View channel** to open the list without joining a channel or starting the microphone. If playback is paused after losing a device, tap **Choose output** in the details.
- **Wi-Fi ↔ mobile data handoff:** During brief default-network drops (up to 8 seconds unless explicitly blocked by Android), TS3 keeps the existing session, channel snapshot, and audio while tolerating transient UDP routing errors, then probes the original session once a usable network returns. If the server responds, the session continues without reconnecting (voice may pause briefly). Otherwise normal recovery runs; if a confirmed network-switch reconnect receives a server clone-limit refusal (`521`), TS3 waits 60 seconds and retries once cleanly.
- **Clean exit:** Always disconnect via the app or connection notification rather than swiping the task away (OEM task killers can bypass exit callbacks). After an identity connection-limit refusal, wait at least 60 seconds before retrying manually.

---

## Appearance and feature help

### Appearance

Directly on **More options → Settings**, choose **Light (default)**, **Dark**, or **Follow system** using inline miniature-preview theme cards. The choice is saved in a separate backup-excluded preferences file and applies across main, identity, and settings screens without starting the microphone. Only **Follow system** reacts to Android theme changes; read/save errors remain visible with Retry and explicit Reset options.

<img src="images/1.4.0/en/settings.png" alt="1.4.0 Settings overview in English showing inline Light, Dark, and Follow system miniature theme preview cards" width="360">

### On-demand feature help

Open **More options → Settings → Help and support → Feature help** at any time for searchable offline guides covering connection setup, invites, bookmarks, identity backups, mic testing, playback routing, floating PTT, sound cues, chat, files, local data, and diagnostics.

<img src="images/1.4.0/en/feature-help.png" alt="1.4.0 Feature help screen in English with search box and grouped topics" width="360">

- Where supported, selecting a topic highlights the target control directly in the app; tap the highlighted control to jump there, or tap **Close tip** to dismiss it.
- Feature help **never opens automatically on launch** and never connects, requests permissions, transmits, or downloads on your behalf.

---

## Updates and identity backups

### Check for updates

Open **More options → Settings → About and updates → Check for updates** for stable releases and an optional remembered prerelease channel. Release notes render native Markdown in your device language with a fixed collapse action returning to your prior scroll position. For compatible official upgrades, tap **Download & install** to download the official GitHub Release APK in-app, verify its SHA-256 digest and signing certificates, and confirm installation through Android's system installer (with browser download fallback); there is no background polling or silent install. Disconnect before installing. See [Installation & Updates](INSTALLATION.md#english).

### Identity backups and restore

Open **More options → Settings → Identity and backups** to choose **Create encrypted backup** or **Restore from backup** directly (**Restore previous identity** appears only when a local verified rollback copy exists). Backups use TS3 Mobile's passphrase-encrypted `.ts3mbak` format with readback verification and exclude bookmarks and connection forms; keep the passphrase separately. See [README — Identity backup and restore](../README.md#identity-backup-and-restore) and [Installation & Upgrades](INSTALLATION.md#english).

> Standard release builds keep desktop TS3 `.ini` import disabled. Debug and explicit opt-in QA builds offer a separate **Import desktop identity** preview entry. Never share an `.ini` file—it contains a private key.

---

## Offline audio diagnostics

<img src="images/1.4.0/en/offline-diagnostics.png" alt="1.4.0 Diagnostics screen in English showing interruption marking, Copy/Save actions, and collapsible connection counters" width="360">

To investigate weak-network dropouts or Bluetooth issues without USB, open **More options → Settings → Diagnostics**:

1. Listen under the network or Bluetooth conditions that reproduce the issue—no computer required.
2. When you hear an interruption, tap **Mark interruption** promptly (or note the time).
3. Disconnect cleanly afterward and tap **Copy** or **Save file** to export the redacted JSON report.
4. Even after an abrupt exit, reopen the app and export persisted records without reconnecting.

The latest three audio sessions retain up to 120 samples (normally ~10 minutes) and 64 events each, recording numeric receive/playback counters, redacted protocol timing buckets, and coarse route/network categories—**with no audio or private connection data**.

---

## Privacy and feedback

**Give the project a Star** opens the public repository via Android's external HTTPS handler without starring automatically or sending session data. Diagnostics leave the app only when you choose to copy, save, or share them; inspect logs, screenshots, and clipboard content first. See [Privacy](../PRIVACY.md), [Support](../SUPPORT.md#english), and [Compatibility & Validation](COMPATIBILITY.md#english).
