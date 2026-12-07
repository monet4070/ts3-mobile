# TS3 Mobile 1.3.1 Release Notes

**versionCode 18 · Requires Android 8.0 (API 26)+ · Compared with 1.3.0 (versionCode 17)**

[简体中文](RELEASE_NOTES_ZH.md) · [User Guide](../../USER_GUIDE.md) · [Install & Upgrade](../../INSTALLATION.md#english) · [Compatibility](../../COMPATIBILITY.md#english) · [Verification Status](../CANDIDATE_STATUS_2026-12-06.md)

TS3 Mobile 1.3.1 is a stability and background-voice patch release on top of 1.3.0. It fixes **floating PTT disappearing during long idle listening**, **Bluetooth playback underruns and slow-start drain-thrashing**, and **Wi-Fi → mobile data handoff disconnects**, while hardening **background wake/Wi-Fi locks**, **classic Bluetooth SCO routing**, **session/notification concurrency**, and **corrupt local storage recovery**.

---

## Fixes & Improvements Since 1.3.0

### Floating PTT Lifecycle Split & Recovery

- **Stays visible during long idle listening:** Separated overlay display intent (`FloatingPttLifecycle`), foreground microphone eligibility (`ConnectedPttPreparation`), and bounded capture leases (`FloatingPttPresses`). While you stay in the same session and channel, the overlay no longer disappears after 5 minutes of idle listening or when the launching background Activity is destroyed.
- **Hard capture caps with safe listen-only downgrade:** Kept the 60-second single-press cap and 5-minute continuous/volume-gate cap; hitting a cap stops and releases the microphone while leaving the overlay visible and idle. If Android revokes microphone eligibility or a real reconnect occurs, the overlay degrades explicitly to **Listen only · Tap to restore talk** (showing **Reconnecting** while recovering) so one tap re-arms through the visible private entry—never recording silently or auto-resuming continuous/gate capture.
- **Screen-lock pause and unlock restore:** Locking the screen hides the overlay and ends capture, then restores visibility automatically on unlock while still in the same session and channel (degrading to listen-only after 10 minutes locked or after a reconnect/revocation).
- **Occlusion, detachment, and notification checks:** Window occlusion callbacks pause capture without dismissing the overlay; unexpected detachment allows at most one bounded reattach before falling back to the connection notification's **Show PTT** recall. **Settings → Floating PTT → Permissions** now checks both app notifications and the **TeamSpeak connection** channel separately with a direct **Open notification settings** shortcut.

### Bluetooth Standard Playback & Audio Pipeline Hardening

- **Standard Bluetooth playback profile and media keep-alive by default:** When Bluetooth output is expected, release builds now default to Android's standard `AudioTrack` performance mode (`PERFORMANCE_MODE_NONE`), 160–240 ms requested buffer capacity, a 40 ms startup threshold target, and an 8-second silence-cushion keep-alive between utterances on Bluetooth media. This substantially reduces cellular/Bluetooth underruns and track churn while leaving wired/speaker low-latency output and the 240 ms per-speaker receive budget unchanged.
- **Fixed slow Bluetooth startup drain-thrashing:** When Bluetooth A2DP `AudioTrack.start()` blocks past 100 ms and triggers a pre-start buffer budget reset, `PlaybackSession` now refreshes its monotonic clock after track start and grants a 500 ms first-speech recovery grace so freshly started tracks do not immediately retire and recreate in a loop.
- **Playback and capture boundary hardening:**
  - Adjusted receive input-queue residence bounds to 120 ms (150 ms when Bluetooth is expected), releasing only the expired packet lease without evicting fresher frames from the same talker; the playback worker requests audio thread priority and parks when idle.
  - Early `ACTION_AUDIO_BECOMING_NOISY` handling now also latches safety mute for warm Bluetooth media keep-alive tracks and Bluetooth detected under the system default route.
  - Classic Bluetooth call (SCO) hardening: serialized in-app communication-route ownership across service instances, recovered idle SCO requests before creating a protected track, checked live SCO input on every positive capture read to discard transition frames and stale encoder state, and ensured Android call routing is released only after track retirement completes.
  - Dynamic speech time-scaling, fixed 130 ms buffering, and Bluetooth media `VOICE_RECOGNITION` capture experiments remain disabled and excluded from standard release builds.

### Stronger Wi-Fi ↔ Mobile Data Handoff Survival

- **Extended default-network drop grace to 8 seconds:** Better covers the multi-second no-route window common during Android Break-Before-Make Wi-Fi → cellular transitions before tearing down the session.
- **Tolerates transient UDP routing errors while connected:** While a TS3 session is established, `StateAwareTeamspeakClientSocket` absorbs transient datagram routing errors (`ENETUNREACH`, `EHOSTUNREACH`, `EPERM`, `ENETDOWN`, etc.) as ordinary UDP packet loss on send and backs off briefly on read while preserving the 1-second ping and 30-second idle timeout cadence. Handshake, closed-socket, and non-transient errors still fail immediately. Seamless continuation across source-IP changes still depends on server and network behavior; normal reconnect and `521` cooldown recovery apply if continuation fails.

### Background Power, Session Concurrency & Storage Recovery

- **Speech-scoped CPU and low-latency Wi-Fi locks:** Renews a timed CPU wake lock during active incoming speech and acquires a low-latency Wi-Fi lock on Android 10+ when connected over Wi-Fi during active speech, releasing both upon entering Bluetooth media keep-alive or silence and retrying transient Wi-Fi lock release failures.
- **Session concurrency and notification reliability:** Dedicated a separate worker slot for read-only liveness probes independent of chat and control commands; cancelled in-flight channel moves and automatic restores on transport loss, manual exit, or replacement; prompted users clearly to retry when Android declines a foreground connection start; hardened private-message and rejected-start notification cleanup; serialized capture snapshot delivery outside the lifecycle monitor; and retained the microphone foreground service type during active sessions until capture teardown finishes.
- **Recoverable local bookmarks and preferences:** Corrupt encrypted bookmark or offline-channel archives are preserved on disk until the user confirms **Clear local data** (re-validating the ciphertext inside the clear transaction, completely independent of TeamSpeak identity). Non-keyed DataStore preferences log and reset cleanly if damaged.
- **Password input and diagnostics polish:** Channel password dialogs keep input strictly in composition memory; connection, bookmark, invite, and channel password fields disable autocorrect consistently; offline diagnostics add closed numeric floating-PTT lifecycle reason codes (`FLOATING_PTT_EVENT`) and explicit empty states when no failure or audio save exists.

---

## Upgrading from 1.3.0

- **In-place upgrade:** Keeps the official application ID (`io.github.ts3mobile.app`) and public signing certificate for upgrading from 1.3.0 (code 17) or earlier signed releases to 1.3.1 (code 18).
- **Before installing:** Disconnect cleanly from the server in the app or notification first. **Do not uninstall or clear app storage**, or your local TeamSpeak identity, bookmarks, connection form, and local chat history will be lost. See [Installation & Upgrades](../../INSTALLATION.md#english) for SHA-256 verification steps.

## Verification Status & Known Limits

- This release preparation passed full three-module JVM unit tests, ktlint formatting, and Android Lint checks. Pre-release physical-device testing on Xiaomi 14 (Android 16) using the separate QA package (`io.github.ts3mobile.app.audioqa`) verified ~1 hour screen-off listening under standard Bluetooth output, same-session Wi-Fi → cellular handoff survival, and elimination of slow-start drain-thrashing. Final signed release APK (`io.github.ts3mobile.app`, versionCode 18) upgrade, signing, and multi-device coverage are tracked in [1.3.1 Verification Record](../CANDIDATE_STATUS_2026-12-06.md) and [Compatibility & Validation](../../COMPATIBILITY.md#english).
- Android can hide floating overlays behind system UI (such as permission dialogs) without delivering a window-visibility callback; in that case **Continuous** or **Gate** mode may keep capturing until the 5-minute cap unless you switch to **Hold** beforehand or return to the app to turn the microphone **Off**.
- Channel files and chat attachments remain read-only downloads (20 MiB per file). Desktop `.ini` import, the Debug local recorder lab, and the audio comparison QA menu are excluded from standard release builds.
