# Architecture

This document describes the **TS3 Mobile** source architecture (including 1.5.0 unreleased additions on top of 1.4.0). See the [releases index](docs/release/README.md) for published builds and [1.4.0 verification status](docs/release/CANDIDATE_STATUS_2026-12-10.md) for device and artifact coverage.

## Session recovery invariants

An unavailable identity key aborts pending recovery without changing any stored material.
Only a confirmed invalid active copy can trigger the existing recovery path.
TS3j publishes snapshots and server disconnects through one consumer outside the
session gate. Detaching the socket invalidates its pending snapshot. Slow listeners
retain only the latest pending state, and the disconnect status precedes the empty snapshot.
Car mode shows changed channels and unverified connections independently of voice activity.

## 1.5.0 channel confirmation and session commands ([ADR 0049](docs/decisions/0049-channel-voice-and-command-admission.md))

The service treats server snapshots as the source of the local participant's location.
Manual and automatic moves share a cancellable path. A successful command may
arrive first, so the service allows one extra second for a matching snapshot
outside the session mutex. A visit changes on switch, own-channel change and
connection readiness. Capture, permission results, PTT presses and encoded
frames check the visit. A failed or unexpected move pauses continuous modes until
the user explicitly chooses a mode. An observed arrival before an uncertain
command result is sufficient if the target still matches.

A per-socket command turn prevents the pinned library from inheriting a second
reliable write on its receive thread. Workers wait outside TS3j and recheck
context before submission. A caller timeout cannot free a submitted turn.
Chat binds to the current channel visit, including leave-and-return cycles.
The [protocol notes](ts3-protocol/README.md#session-command-admission) describe
deadlines, handoff probes and the separate disconnect path.

## 1.5.0 channel chat images, optional moderation, group icons, and extra identities ([ADR-0048](docs/decisions/0048-chat-images-moderation-groups-and-profiles.md))

- **Channel chat image send & bounded inline auto-preview:** `ChannelAttachmentFormatter` builds round-trip-verified `[url=ts3file://...]` links (bare `ts3file://` for bracketed IPv6) within `MAX_TEXT_INPUT_BYTES`; `ChatImageUploadPreparer` strips EXIF and compresses images under 4 MiB; `ChatImageSendDialog` uploads to `/` and submits via `SessionChatController.sendChannelMessage` without disturbing drafts (channel chat only, never private chat). `ChatInlineImageScope` serializes in-memory downsampled previews (16 MiB LRU) behind `Ts3jChannelFileTcp.stage(..., maxBytes)` pre-transfer size checks (4 MiB auto / 10 MiB manual) and `ChatImagePreviewPreferences` (`ts3_chat_image_preview.xml`, backup-excluded); external HTTP(S) images are never auto-fetched. A preview still waiting in the chat queue is cancelled when its last card leaves composition. The session file slot lets a user-requested transfer reserve the next admission behind an active automatic preview.
- **Optional lightweight moderation:** `Ts3jModerationCommands` and `SessionModerationActions` add bounded `clientmove`, `clientedit (client_is_talker)`, `clientkick`, and temporary `channelcreate`, gated by `ModerationPreferences` (off by default, backup-excluded) and `SessionModerationHostState`.
- **Group icons, welcome banner & channel tree polish:** `StateAwareTeamspeakClientSocket` captures `virtualserver_welcomemessage`, `notifyservergrouplist`, and `notifychannelgrouplist`. A cancellable session task requests group metadata after connection readiness and republishes the snapshot on completion. Its worker yields admission to foreground commands before submission; `GroupIconRef` separates local built-in IDs (`100..600`) from custom `ServerImage.Icon` assets loaded lazily via `ServerImagePreviewScope`; `ChannelSpacer` parses root TS3 spacer dividers; `ChannelParticipantRow` adds a subtle active-speaker tint.
- **Extra identity profiles & bookmark binding:** Default identity storage (`ts3_identity`) is untouched. `IdentityProfileStore` / `IdentityProfileRepository` store up to 9 extra named profiles in a separate Keystore-encrypted, backup-excluded DataStore (`ts3_identity_profiles`) sharing `IdentityUseGate`. `ServerBookmark` adds optional `identityProfileId` (`BookmarkCodec` v1/v2 backward-compatible); connecting with a deleted bound profile fails closed.

The protocol mutates the canonical membership and channel store as events arrive.
Channel enumeration and first appearances in other channels on a large server
share a 16 ms publication window. The own channel, existing member updates and
leaves publish immediately. Views are reused when their source did not change.
The service renders notifications from current state outside its session generation
lock, allowing real-time voice admission to proceed while Android delivers one.

## 1.4.0 settings, listening, feedback and floating PTT additions

- **Settings IA and unified controls ([ADR-0043](docs/decisions/0043-settings-information-architecture.md)):** `AppSettings` organizes Settings Overview into four domains with live current-state summaries and distinct in-app/external indicators (`SettingsAction.external`). `ListeningAudioSettingsScreen` merges device routing and playback profile under a single collapsible `CompactAudioDevicesStrip`; `NotificationsSettingsScreen` consolidates Connection, Private message, and Poke notification channel checks; `AboutUpdatesScreen` consolidates version metadata, update check, and repository link; `SettingsOptionCard` and `SettingsFlatRadioRow` unify right-aligned selection controls; `SettingsSection` provides optional `ⓘ` progressive-disclosure dialogs.
- **Per-participant audio control & persistence ([ADR-0044](docs/decisions/0044-persistent-participant-audio.md)):** `ParticipantAudioController` separates per-participant gain/mute state and priority-speaker tracking from `TeamSpeakService`. `ParticipantAudioPreferences` persists stable TeamSpeak UIDs (excluding `session:` keys and default 100%/unmuted entries) in an isolated, backup-excluded DataStore (`ts3_participant_audio`) with a 200-entry LRU bound and a dedicated Keystore key. An ordered writer migrates legacy plaintext and handles edits and resets. The session collaborator applies saved stable overrides at each manual connection.
- **Priority speaker ducking:** `Ts3Participant.isPrioritySpeaker` maps `client_is_priority_speaker` in `ts3-protocol`; `OpusAudioPlayer` forwards active priority speaker IDs and the ducking toggle into `PlaybackStreams` and `ParticipantGainMixer`, smoothly attenuating non-priority talkers by -10 dB via existing `GainEnvelope` ramps when a priority speaker in the current channel has audible PCM. The playback worker checks primitive speaker IDs.
- **Voice cues, earcons & haptics ([ADR-0045](docs/decisions/0045-earcons-and-haptic-feedback.md)):** `OggOpusDecoder` decodes bundled 48 kHz mono Ogg/Opus English female voice cues (~69 KiB total, Apache-2.0 FP32 Kokoro-82M v1.0 `af_kore`/`af_heart`) via the existing `libopus` JNI decoder (`SoundCueAssetLoader`), while `EarconSynthesizer` generates crisp PTT mic clicks and compact fallback earcons on the JVM. `EarconPlayer` plays cached PCM clips without acquiring audio focus, using `USAGE_MEDIA` for media outputs and `USAGE_VOICE_COMMUNICATION` for Bluetooth call mode. `SoundCuePreferences` (`ts3_sound_cues`, backup-excluded) and `FeedbackPolicy` gate live audio and previews against `playbackMuted`, `audioRouting.safetyMuted`, and unconfirmed Bluetooth routes. The service-owned player starts muted and cancels active and queued cues when the route changes or is lost, so `SAFETY_MUTE` and muted/unconfirmed states vibrate only. `SessionFeedbackObserver` detects PTT, safety-mute, connect/reconnect, channel switch, and debounced same-channel peer transitions from `TeamSpeakServiceState`, and `PokeAlertObserver` forwards incoming pokes from `ChatState` so background feedback can honor Android interruption settings.
- **Floating PTT ergonomics:** `FloatingPttPreferences` stores `edge_snap` and `idle_opacity` (35–100%) and writes opacity only when the clamped percentage changes. `ProbeOverlay` and `OverlayPlacement` store portrait and landscape positions independently (docked or free) and dim idle collapsed overlays. `ProbeOverlayCard` adds an expanded playback-mute toggle routed through `ConnectedPttPreparation` (disabled while Bluetooth safety mute is latched).

TS3 Mobile is a single-server Android client. It keeps the TeamSpeak session in a foreground service, exposes immutable state to Compose, and isolates protocol and audio implementations behind small interfaces.

## In-app updates

The independent `updates` page checks public GitHub Releases only when the user opens
it, changes the remembered prerelease choice, or explicitly retries. `UpdateController`
owns page state and rejects canceled/stale results; its mutex serializes blocking
metadata requests. `GitHubHttpClient` bounds HTTPS redirects, time and response size,
and `GitHubReleaseJson` binds release assets to their `BUILDINFO.json`. Android version
codes decide update availability; app ID, certificate and Android compatibility are
reported separately. From 1.4.0, the application process owns the verified APK download
and the installation session. Private broadcasts deliver installer results, and the resumed
update page opens system confirmation. Cache metadata allows permission recovery after
process death. Startup and package replacement clean stale update cache files. Checks and
downloads start from the update page, which also offers a browser download. Updates and
identity backups use the shared fixed settings header.
In the full release-note reader, either Back action restores the summary scroll
position; the reader also has its own fixed collapse action.
Markwon renders bounded Markdown to native text, including GFM tables/tasks and
strikethrough; Compose supplies text scale and theme colors. Description links and
images render labels/alt text without navigation or fetching. Explicit official
release/download buttons retain navigation ownership. No HTML/image-loading plugin
or WebView is used. See [ADR 0036](docs/decisions/0036-manual-update-checks.md).

## Offline audio diagnostics

Offline audio diagnostics retain numeric receive/playback evidence without USB.
`PlaybackDiagnostics` exposes per-generation counters and interval peaks; the service
samples them on IO and observes only coarse route/focus/network categories.
The application-owned `AudioDiagnosticRepository` appends bounded checkpoints and
survives service replacement, retaining three audio generations with 120 samples
and 64 events each. Normal retirement supplies a final snapshot. Recovery stages
each batch until a newline-terminated, valid `M` marker commits its rows; a torn
batch cannot end a previously open generation. If async attachment misses older
playback generations, `PLAYBACK_GENERATIONS_MISSED` reports the exact observed gap
without caching extra snapshots or blocking playback.
`audio` extends report/v2 without removing `session`/`history`. `counterKeys` and
`peakKeys` label compact numeric arrays; counters are not network-loss percentages.
No voice, endpoint, identity, client/device name or payload is stored. Formatting,
clipboard preparation and document writes stay off the audio/UI threads. See
[ADR 0035](docs/decisions/0035-offline-audio-diagnostics.md).

## Audio playback and capture lifecycle

The audio review follow-up is specified in
[the repair plan](docs/plans/AUDIO_REVIEW_FIXES_2026-10-24_ZH.md).
`OpusAudioPlayer` owns playback routing and its worker; the serialized,
JVM-testable `PlaybackSession` owns bounded output replacement and retry timing.
The playback worker exclusively mutates the session. UI and routing calls only
advance an atomic generation; timeline writes recheck it before submitting PCM.
Stop invalidates first, interrupts the worker and joins only off the main thread.
Failed retirement keeps the old control reachable and blocks a new output until
cleanup succeeds. Successful samples accumulate across short talkspurts to clear
the failure streak, and idle wall time advances the limiter's release envelope.
Participant mute transitions use `PlaybackAdmission` tickets and coalesced
`PlaybackInvalidation` commands. Only the affected client's prepared/queued media
is revoked; the worker preserves other valid unmixed leases and decoders. Late
commands retain post-unmute generations that have already reset their decoder.
Mixed PCM, render references and output still retire together, with a fresh
timeline/head origin and shared limiter reset; other participants' gain envelopes
remain. Global mute/routes/stop retain global protection, and participant
commands cannot shorten a retry deadline. See
[ADR-0032](docs/decisions/0032-participant-playback-invalidation.md) and
[offline measurement](docs/testing/IMPROVEMENT_B12_2026-11-07_ZH.md).
`ParticipantAudioSettings` converts slider ratios below unity to PCM gain with
an exponent of 5/3, inverting a [loudness approximation](https://doi.org/10.1121/1.1908048)
to target roughly -10 dB at 50%. Unity and the existing 100–200% boost are unchanged.
The mixer still consumes amplitude gains and applies the existing ramp and shared limiter.
Playback failure guidance is shown only for an established connection. Retirement
errors during intentional disconnect remain diagnostic events without prompting
the user to reconnect. `MicrophoneController` owns capture/send serialization;
`MicrophoneFeedback` owns permission messages and failure-state reporting, and
`MicrophoneTeardown` owns stop completion and its watchdog.
An output that cannot be released blocks replacement. A failed session exposes
`PlaybackStatus.FAILED`, consumed by service state, UI, notifications and a fixed
diagnostic event; aggregate receive/recovery counters are emitted once on
close without media or participant data, and are retained in the offline archive. `MicrophoneVoiceSource` invalidates the
send generation synchronously, while capture stop/close runs on the controller's
IO dispatcher under its transmit mutex. Capture routing revisions invalidate
queued audio, partial input and DSP history before new-route samples are encoded.
`CaptureResources` owns creation rollback and cleanup. Capture stop requests close
the send port immediately; the microphone foreground type remains until actual
resource release. Service destruction requests stop without joining the main
thread and retains a cleanup completion callback across service-scope cancellation.
The framework controls foreground-service lifetime after onDestroy; a permanently
blocked HAL cannot be safely forced to release from Java. Such a timeout records a
fixed event and keeps resource ownership. Volume updates preserve denoiser history
and frame assembly; acoustic route revisions reconfigure effects and DSP. Unrelated
route-list/error updates do not invalidate capture.

## Modules and boundaries

The More menu keeps session actions and opens an in-activity Settings destination.
The two pages share the persisted application theme and the live service binding.
The session UI is suspended with its saveable tab/scroll state retained, so opening
Settings does not read hidden chat or create a new connection. Private-message
notification navigation can still return directly to chat. Microphone tuning
commits on exit; a local test can run offline or during a connected session with
voice capture off. A lifecycle, connection or input change stops the test.
See [ADR 0038](docs/decisions/0038-settings-navigation.md).

```text
Compose UI / MainActivity
        │  intents and immutable StateFlow
        ▼
TeamSpeakService (Android application layer)
        ├── Ts3SessionClient (protocol port)
        ├── OpusAudioPlayer / OpusMicrophoneCapture (audio ports)
        └── Application-owned IdentityRepository → IdentityStore / IdentityVault (local encrypted storage)
                │
                ├── ts3-protocol (JVM models, session adapter, channel ordering)
                └── audio-opus (JNI libopus/RNNoise and Android audio I/O)
```

`ts3-protocol` is JVM-only and does not import Android classes. `audio-opus`
contains the concrete audio infrastructure and depends on protocol data types,
not on Compose. The Android `app` module owns lifecycle, permissions,
notifications, reconnection orchestration and user-visible error mapping.

Microphone tuning persistence is app-owned: `MicrophonePreferenceController`
merges field edits with delayed reads and serializes durable revisions through
`MicrophonePreferenceDataStore`. Its separate Binder StateFlow reports save
status without coupling it to connection-state resets. All applications are
posted in order to the service main handler and use the existing microphone
configuration entry; loading/resetting never requests capture or restores a
capture mode. Unknown/corrupt preferences are not silently overwritten, and only
an explicit tuning reset can replace an incompatible schema. See
[ADR-0023](docs/decisions/0023-persistent-microphone-preferences.md).

## State and concurrency

`TeamSpeakServiceState` is the single UI state model. The service publishes it
through a read-only `StateFlow`; UI code never mutates service state directly.
`ConnectionCoordinator` owns the session-epoch state and the connection/
reconnect state machine behind the internal `ConnectionCoordinatorHost` seam;
the host exposes behavior-level operations (start/stop playback, identity
creation, microphone control, foreground teardown) rather than component
references, so the coordinator is JVM-unit-testable with a fake host and a
substitutable session factory. Session replacement is guarded by a `Mutex` and
`SessionGeneration`, a
thread-safe monotonically increasing lifecycle token. The protocol adapter uses
the equivalent `SessionGenerationGate` to serialize generation checks with
snapshot mutations, so callbacks from an old session cannot write into a new
snapshot. A per-connection `ConnectionAttemptGate` atomically orders asynchronous
failures with the `CONNECTED` status; a failure cannot be overwritten by a late
success notification. `MicrophoneController`
owns microphone permissions, push-to-talk intent, capture lifecycle and the
separate transmit mutex; it updates the shared immutable service state through
the application-layer state flow.

`ConnectionMonitor` observes default-network transitions, a bounded post-switch
probe and transport/watch ticks through the protocol port and monotonic clock.
Facts carry the captured session, listener, epoch and (for probes) network
generation. It owns no scope, service state or recovery action. The coordinator
retains identity-lease job registration, validates facts, atomically claims the
listener and applies existing terminal/reconnect/exit policy. Clock gaps are
observations only; voice silence never triggers a probe. A default-network gap
gets eight seconds before recovery, and while established,
`StateAwareTeamspeakClientSocket` tolerates transient UDP routing errors (such
as `ENETUNREACH` / `EPERM` during Wi-Fi teardown) without aborting the ts3j
reader or microphone loops. If a usable default returns first, the
coordinator probes the existing TS3 transport without exiting or pausing audio.
An explicit network block, closed socket, or actual transport failure still
takes precedence. Whether the server accepts continuation across source IP
changes still depends on server and network behavior. See
[ADR-0034](docs/decisions/0034-session-bound-connection-monitoring.md).

`ConnectionRecovery` maps the coordinator’s network check and the last
observed channel before loss to a display state. A queued probe proves neither
loss nor a server reply. A reconnect preserves the channel ID across retries,
including another loss during an automatic move. The UI compares it with the
local participant’s confirmed channel only after the move has settled. Manual
joins, later server moves and new sessions retire the comparison. No password
or channel name is copied into the recovery state. The session notice releases
PTT before opening details. Checking the channel only navigates to the channel
list. The notification reports a mismatch without adding the channel name.
These signals never authorize a microphone, acknowledge a safety mute, schedule
a retry or start another network probe.

`SessionSnapshotStore` is the protocol adapter's synchronized mutable boundary.
It converts ts3j events into immutable `SessionSnapshot` values before crossing
the module boundary.

Channel files are scoped to a channel visit. The server image and own-avatar
ports are scoped to the connection. Only the own-avatar port can write in the
server asset namespace, using the connected identity's avatar path. Transfers
share TS3j negotiation and a single slot on the session's resolved peer.
Android stages channel uploads and prepares avatar JPEGs. Preview decoding and
the bounded session cache stay in Android UI code.
See [upload negotiation and completion](docs/decisions/0046-channel-file-and-avatar-uploads.md).
See [image preview qualification](docs/testing/SERVER_IMAGE_PREVIEW_2026-11-24_ZH.md).

Chat attachments are parsed as bounded, typed file references, not URLs for the
network resolver. Their virtual server UID must match the current voice session;
the adapter uses a bounded `whoami` on that session when its welcome
packet omits the UID. The file handle also captures the target channel lifetime
and the app's connection attempt. If a matched attachment's BBCode label
contains a Unicode replacement character, the Android renderer shows the decoded
filename instead without changing the stored or copied message. Confirming an
attachment and browsing channel files share staging and explicit document-picker save.

`Ts3jSessionClient` keeps its public no-argument construction compatible while
obtaining sockets through an internal `Ts3jClientSocket` port. The production
adapter delegates to ts3j; JVM facade tests use a fake port to exercise session
replacement, stale event delivery and connection-status ordering without UDP.

The [bundled TS3j reader](tools/ts3j-patches/README.md) keeps voice and whisper
counters separate. Both accept 0x10. The minimum body is five bytes from the server
or three from a client, followed by any whisper target. A 0x40 trailer is consumed
only when bytes remain. The reader checks the eight-byte session marker on plain
voice before parsing or updating its sequence estimate. This marker cannot prove
payload integrity. Only a parsed packet authenticated by EAX advances the encrypted
generation. Authentication uses the original flags.

The maintained TS3j client dispatches each checked VOICE packet through
[`LegacyOpusVoice`](https://github.com/monet4070/ts3j/blob/10a8696ffa8907395bb62c3977ef60ebf5f7b837/src/main/java/com/github/manevolent/ts3j/protocol/packet/handler/client/LegacyOpusVoice.java) while the header and body are still paired.
`readPacket()` returns the original body once per datagram. Server Opus Voice
with `0x10` and only optional `0x40` and `0x80` flags can carry 2–4 equal-width
mono 20 ms segments. Each must have the same code-0 TOC and contain 3–1,276
bytes. The existing UDP reader limits the entire datagram to 500 bytes.
The bundle check precedes the single-frame rule so count 4 is recognized.
Each callback receives its own segment with sequence `(S + i) & 0xffff`.
The timing QA build copies the UDP timestamp to the first callback only.
The Kotlin adapter forwards callbacks directly to `Ts3jVoiceReceiver`.
Any non-matching layout
falls back atomically to the single-frame compatibility heuristic (skipping one byte
only when the original packing code is nonzero, the next header indicates one mono
20 ms frame, and a CELT code 2 pair does not fit). Regular libopus inspection and
decode isolation still run per segment. Whisper, music, empty markers and outgoing
packets are unchanged. See [issue 36](docs/testing/ISSUE_36_LEGACY_OPUS_ZH.md) and
[the bundle unpacking plan](docs/plans/ISSUE_36_OPUS_BUNDLE_PLAN_ZH.md).

On a failed authentication, the reader can try the previous generation for a late
packet within the 100-packet rollover window and the next generation. A plaintext
sequence estimate can be off by a wrap when the gap reaches 32,768. Bounded
retries cover both adjacent estimates. With no reliable estimate, seven extra
attempts spread across a 32-failure cycle cover offsets +2 through +8. A valid
current or newer encrypted packet resets the cycle. No background timer runs.
Control packets retain their separate validation and connection error handling.

`Ts3jVoiceReceiver` forwards Opus Voice and Music to the active listener. Other
codecs and the two single-datagram read failures use the default Kotlin listener
callback `onVoicePacketReadFailure(reason, reportDiagnostic)`. Kotlin listeners
retain their existing source behavior. Java implementers must supply that method
when rebuilding against the new interface. The app counts each rejected packet,
separates unsupported codecs from read errors, and writes at most six entries per
reason per socket. After three initial entries the intervals are 5, 30 and 300
seconds. The first run of 20 consecutive failures with gaps at most two seconds
adds one stall event per user session. Unsupported codecs show an immediate
warning in Diagnostics. Valid nonempty Opus input, a new channel or a new
connection clears the warning. Counters survive a channel change.

`OpusAudioPlayer` plays incoming speech on the media stream by default without acquiring audio focus.
`AudioDeviceRouter` observes available media outputs and physical inputs separately without setting Android's audio mode or communication route in media mode.
`AudioDeviceSettingsScreen` exposes temporary, non-persisted microphone and playback choices (labeling built-in microphone positions when known and numbering duplicate names without raw addresses), including independent LE Audio input/output preferences on `AudioRecord`/`AudioTrack`.
When Android exposes a classic Bluetooth communication device, `BluetoothCallRoute` backs an explicit, non-persisted **Bluetooth call (use headset microphone)** output option that is never auto-selected; selecting it enables SCO playback and paired headset capture, and leaving the route, disconnecting, or hitting output failure releases the call request.
`BluetoothPlaybackGuard` checks the actual `AudioTrack` route across output lifetimes (and waits for SCO confirmation when Bluetooth call is selected). While a
required Bluetooth route is unconfirmed, the track stays silent and stale PCM is discarded.
Device removal, unexpected Bluetooth fallback, and output route timeout latch a safety mute.
Reconnecting a headset cannot resume playback. The app passes the displayed session and routing snapshot
to the service for explicit acknowledgement. Under the device lock, `AudioDeviceRouter.resumePlayback`
checks the current outputs before unmuting, keeps Bluetooth retries muted until accepted, and rejects stale
snapshots. Shortcut actions can only resume ordinary mutes. The original no-argument acknowledgement
remains available for callers that deliberately confirm the current route. Actual output checks still belong
to `BluetoothPlaybackGuard`.
See [ADR 0039](docs/decisions/0039-media-friendly-voice.md) for the trade-offs and device checks.

`ChannelRestorePolicy` keeps the last channel target, including its password,
outside the session callback implementation. A reconnect snapshot cannot replace
that target while restoration is pending, and an already-restored channel is not
joined again.
Manual and restore joins capture both the protocol session and listener before
dispatch; completion and cleanup recheck those identities under the session epoch.
Restore completion also refreshes chat's switching state, including on refusal.

## Visual presentation

The November 8 presentation refinement uses sans-serif heading roles and separates
dialog headers, scrollable content and actions. Search result rows own their icon,
name, channel context and join affordance. Microphone settings group gate, gain and
processing; only the level indicator collects live samples. Its Slider track shares
the threshold's -60..-15 dBFS coordinate space, including RTL, while the numeric
readout retains the actual RMS. Values outside that visible range clamp the fill,
not the measurement. Chat renders incoming/outgoing bubbles and centered system
notes without changing message storage, visibility/read tracking or send outcomes.

The Compose layer follows TailSync's warm Canvas palette, with a cream light
default, coordinated warm dark preview tokens and restrained 4/6/10 dp geometry.
The app-owned `ThemePreferenceController` serializes a separate appearance
DataStore and publishes selection/save status. `ApplicationTheme` wraps the three
Activity roots; unset remains Light and only System follows configuration.
Appearance has no service/audio port and updates Compose/bar contrast without
recreating components. Unsupported/corrupt preferences remain visible errors;
explicit appearance reset never touches identity or microphone settings. See
[ADR-0033](docs/decisions/0033-persistent-appearance.md).
`ui/theme` owns colors, typography and shapes; `UiComponents` owns shared panels
and icon tiles. `AppIcon` renders
bundled Lucide 0.468.0 vector drawables without a runtime icon dependency.
Connection fields, status surfaces, session header/navigation and channel
password entry are separate components. `ServerHistorySection` renders the
imported history store's endpoints and forwards selection/removal callbacks.
The background dialog and deferred microphone state use the remote application
ports. Service state and callbacks remain the
single source of connection and audio behavior. See ADR 0010.

The offline form groups address and port, then nickname and password. The
stage holds the invite action. Its height follows the available window before
keyboard insets, so showing the keyboard can scroll the form without resizing
the cover. Only the offline screen's bundled artwork and thumbnails use the
warmer color treatment. Custom photos retain their original dim setting.

Recent rows use the existing history callback,
even when a unique bookmark supplies a display name. Only explicit bookmark
selection applies stored parameters. The first three bookmarks are shortcuts
to fill the form. All bookmarks opens the existing dialog for direct connection
and management. No credentials are stored in the history list.

The native splash or legacy overlay starts a single connection reveal timeline.
Connection phases update the same action in place. Only the incoming session
sheet animates on successful connection, so the previous form and voice controls
never coexist. Reduced motion and disabled system animators skip the transition.

The overflow menu groups session actions and audio/tools.
`SessionAudioActions` owns route selection, search/presence shortcuts and
playback mute; shortcuts release PTT before opening their existing dialogs.
Session tabs use one row with a separate, localized unread badge and scroll
the selected tab into view when space is limited. Microphone mode selection
uses the component's measured width, switching to a menu for narrow layouts
or larger text. See [device and regression evidence](docs/testing/UI_LAYOUT_2026-11-02.md).

The follow-up completes Material 3's elevated surface and inverse-color roles,
which are independent of the base `surface` color. Menus and dialogs therefore
inherit warm colors without per-popup overrides. `ChannelParticipantRow` now
owns the compact roster row and its icon-only poke shortcut; `ConnectedContent`
shares captured-recipient creation across channel and Users entry points. The
existing dialog and application layer still validate session/identity and own
sending. Connection and app-bar headings omit promotional subtitles and the
duplicate introduction icon. See [feedback refinement checks](docs/testing/UI_REFINEMENT_2026-11-02.md).

The full-app UI refinement uses a dark warm live-speaker header stage
(`SessionHeader` + `SessionAudioActions`) paired with a `26.dp` rounded warm
paper workspace sheet (`ConnectedContent`). While connected, `MainScreen`
merges the overflow menu into the top stage alongside the Bluetooth/audio route
pill, quick actions, and (on the Channels tab) a horizontal live-speaker rail
whose avatars open an inline quick-volume bar. Inside the sheet, `ChannelList`
renders a refined classic TS3 tree (compact rows, vertical tree guide lines,
`3.dp` terracotta accent bar + `Current` badge, icon-only join arrow, 48 dp
poke targets); `ParticipantList` groups current vs. other channels with
tap-to-expand volume; and `ChatPanel` renders borderless soft-tonal bubbles.
The overflow menu (`MainScreenMoreMenu`) opens `CarModeScreen`. Only the resumed
screen holds the host view awake, restoring its previous value on pause or disposal.
`CarModePanel` stacks the channel picker, speaker card and talk pad in portrait.
Landscape swaps the two columns without changing reading order within a column.
The channel and speaker area uses 48% of the available row and the talk pad
uses 52%. The pad follows the session palette. Red is reserved for confirmed
transmission. During a network check the speaker display keeps active speech
visible and shows the check while idle. Reconnecting disables the pad.
On both launch and recreation, `MainActivity` waits for the first local service
binding result before composing the session UI. This keeps a temporary offline
screen from consuming saved navigation and control state. A rejected or failed
binding falls back to the offline UI. A real disconnect clears car mode.
The side and trigger survive recreation. Pending output confirmations are
discarded, and `CarPress` belongs to one live
channel visit and is released on focus loss, cancellation, rotation, opening a
sheet or exit. A pending tap is cancelled if the channel visit, input context
or intended action changes before release. Confirmation preserves a physical
hold and the keyboard focus needed to stop. The pad waits for service
confirmation before showing transmission.
`SpeakerTelemetry` tracks the leading speaker, additional count and last turn
with a clock scoped to the open screen. Car mode does not select an audio profile.

During a safety mute, Channels and Users replace the output controls with
`PlaybackRecoveryAction`. Chat places the same action above the voice bar so
it remains available when the keyboard hides the header. Opening it releases
PTT. These views and car mode share `PlaybackOutputPicker`, which lists the
service routes and omits the earpiece in car mode. Confirmation requires a
successful selection that is still present. Automatic output warns that Android
may use the phone speaker. The pending choice is local to the open sheet and
is discarded on reconnect, session change or recreation. Only playback is
resumed. An ordinary mute still toggles directly.
At the bottom of the sheet, `MicrophoneControl` and `CompactChatVoiceBar`
render as a floating pill voice island (inline mode dropdown, hero PTT/status
pill, and vertical `MicrophoneVolumeShortcut`) above minimalist bottom
`NavigationTabs`. Disconnected `ConnectionForm` keeps a calm single primary CTA
and reuses the existing modal `BookmarkListDialog` (`BookmarkCard` optionally
shows direct channel IDs).

Poke member actions now render an original outline SVG through the matching
Android vector. Submission preserves both the selected tab and conversation;
`PokeFeedbackEffect` reports completed outcomes through a brief snackbar.
`PokeMessage` accepts omitted optional reasons, while sender/session validation
remains at the existing boundaries. `PokeAlertObserver` observes chat state and
app visibility, deduplicating generic background notifications via
`PokeNotifications`. Foreground notices remain in-app; notification content and
intents contain no participant/server/message details. Channel-detail UI and
app plumbing are removed; the protocol's optional read-only port remains for
compatibility. See [verification](docs/testing/POKE_UX_2026-11-02.md).

`AwayStatusButton` renders the original coffee/clock vector and confirmed-away
emphasis, exposing pending/unconfirmed states through accessibility semantics.
It opens the existing presence editor without changing synchronization rules.
The overflow support action delegates through `MainActivity` to `ProjectLinks`,
which owns the verified public repository URL and Android HTTPS intent/error
handling. No session data enters that intent. See [checks](docs/testing/AWAY_SUPPORT_2026-11-02.md).

## Task removal and bounded exit

Task removal, UI disconnect and notification disconnect use one coordinator
request path. `SessionRequestOwnership` assigns a monotonically increasing
request revision; a newer connection invalidates an exit's right to clear state
or stop the service. `SessionExitRunner` executes cleanup for a captured socket
without owning the active session. Registered exit jobs form a barrier before
new attempts start shared audio, including exits queued after a new connection.
Terminal failure cleanup holds the attempt mutex and guards state mutation with
`SessionGeneration.withActive`; both terminal and explicit-exit service teardown
re-check ownership in one main-thread notification/`stopSelfResult` action.

One monotonic two-second target covers protocol exit, lock waiting and parallel
audio stops. With voice already detached, the captured session sends its exit
before shared-audio cleanup or session-mutex waiting. Server confirmation remains
distinct from cleanup timeout/failure (`EXIT_CLEANUP_OVERRUN` / `EXIT_CLEANUP_FAILED`).
Native/scheduler overruns are reported and final local audio
cleanup completes before new audio starts. Handshake sockets close before lock
waiting. `close()` keeps its local-release meaning; the optional protocol
`disconnectBounded` method has a no-I/O `UNSUPPORTED` default for other adapters.
The pinned ts3j adapter sends the existing encrypted reliable command and requires
this socket's own server leave notification for `SERVER_CONFIRMED`. Per-socket
`SocketOperations` interrupts and reclaims registered blocking writers, including
writers queued behind the library's command monitor, inside the same deadline.
A local close or UDP ACK cannot serve as confirmation.

`onTaskRemoved` only registers work and appends an in-memory journal category.
Explicit `stopWithTask=false` preserves the callback opportunity and retains the
Android default; `START_NOT_STICKY` stays unchanged. Home/lock/Activity lifecycle
does not invoke this path. Android process killing can bypass callbacks entirely
or deliver them only to a new process that no longer owns the session, as
[verified on Xiaomi / Android 16](docs/testing/TASK_REMOVAL_DEVICE_2026-10-17.md).
See [ADR-0008](docs/decisions/0008-task-removal-bounded-exit.md).

## Terminal identity-limit refusal

`ConnectionFailure` owns a cycle-safe classifier with terminal command precedence.
`CLONES_LIMIT` is nonretryable at the protocol boundary. On manual connection or
an established-session refusal, `ConnectionCoordinator` detaches the listener,
closes the captured handshake before cancellation and publishes manual guidance.
For a reconnect rejected after a confirmed default-network generation change,
`ReconnectEngine` may wait 60 seconds and try once more. It never loops on clone
refusals, and a failed final attempt stops recovery. A healthy post-switch probe
updates the live session’s network generation so a later same-network failure
does not inherit the exception. The wait is not a server cleanup or unban promise.
Epoch checks reject late callbacks and cancel waits on exit or replacement.
The network-switch probe reports local non-submission, an unconfirmed command,
a server reply, or a closed transport. Local contention can trigger one retry
inside the existing five-second budget. After repeated local non-submission,
the watchdog continues to observe the transport.
See [ADR-0011](docs/decisions/0011-manual-refusal-and-form-memory.md).

During the ts3j `RETRIEVING_DATA` phase, `Ts3jHandshakeReplyHandler` records
the server rejection on the socket before the disconnect can interrupt the
waiting connect operation. The connect path reports that outcome once, even
if the asynchronous exception callback is late. Sanitized logging includes
only the failure class, retryability and the numeric server error ID if present,
not the rejection text. See the [handoff investigation](docs/testing/NETWORK_HANDOFF_2026-11-28_ZH.md).

`TalkspurtMicrophone` separates active capture from queue readiness. A temporarily
empty queue returns an empty frame while still ready, which the pinned ts3j
sender skips. Explicit capture stop makes readiness false and produces the end
marker. Source failures report once and end capture readiness. The protocol
module stays JVM-only; `OpusMicrophoneCapture` supplies its capture-active state.
The lock-pinned TS3j keeps its original sender. The optional on-demand fork
subscribes to capture availability and authorization changes through
`Ts3jMicrophoneBinding`. A parked sender wakes for the next talkspurt, keeps
its cadence through temporary empty reads, and stays authorized through the
existing microphone gate. A delayed tick does not replay missed periods.

## Diagnostics

`DiagnosticsRecorder` is a thread-safe, in-memory counter owned by the service.
It records connection attempts, reconnects, failures and audio frame counts
without storing host names, passwords, nicknames or participant data.
`DiagnosticsSnapshot.toRedactedJson()` is suitable for bug reports after the
user has reviewed it.

The service owns `SessionDiagnostics`; the application owns a shared
`SessionDiagnosticWriter` and atomic `DiagnosticJournal` with at most 128
fixed-category events in no-backup storage. Events append in memory on callback
threads. Service destruction seals that producer and requests persistence;
the single IO writer serializes old and replacement events without waiting on
disk in `onDestroy`. Its v2 report wraps
the existing counters and the persistent event history, including power flags
and Android 11+ process-exit reason codes. `SessionNotifications` applies
foreground types and stop immediately; it coalesces ordinary content updates
and confirms the final revision with bounded content-only retries.
Every rejected foreground connect either preserves an active foreground session
or promotes a temporary rejection notification and closes that start. A late offline
notification mute also closes its service start. Private-message notification
updates keep the prior action until the replacement is posted, then cancel the
retired action. Failed posts cancel their unpublished action.
`BackgroundRuntimeController` connects Android
power state and an opt-in preference to the JVM-tested `SessionPowerController`;
timed leases renew for connected sessions, and recovery has a two-minute budget
that survives transient ERROR states and resets for a new manual connection.
`DefaultNetworkMonitor` retains default-network identity, capability and blocked
state for switch-aware liveness checks and reconnect waiting.
The connected-session watch also observes silent transport closure. A per-attempt
volatile latch publishes ts3j watchdog disconnects; pending server disconnects
defer to callbacks, preserving terminal kick/ban behavior. Atomic listener claiming
and session/epoch checks prevent duplicate and stale loss reports.
Read-only liveness probes have a worker slot separate from chat and control
commands. The bounded wait covers the probe slot, FIFO submission and response,
and cancellation interrupts the worker. Transport loss, manual exit and session
replacement cancel in-flight manual moves and automatic restores. Reconnect
closes the lost socket before waiting for audio ownership. If the old operation
keeps the session mutex, recovery fences capture and reclaims resources after release.

`SuccessServerHistoryStore` shares one preferences DataStore between the service
and the view model. Only an accepted current-session success stores host/port,
with ten-entry recency and deletion. The form's initial history load cannot
overwrite user-edited endpoint fields. This successful-endpoint history remains
separate from `ConnectionSettingsVault`, which AES-GCM encrypts the last form
(host/port/nickname/password) in a serialized preferences DataStore with a
separate Keystore alias. `ConnectionFormMemory` merges delayed loads per field
without overwriting edits or attaching an old password to a new endpoint.
`MainViewModel` conflates delayed saves and waits for a save attempt before
queuing a connection in memory. The resumed activity handles the notification
permission and starts the foreground service. If Android declines the start,
the request is consumed and the activity prompts the user to retry. A missing snapshot falls back to legacy
history without changing identity storage. The snapshot is excluded from backup.
See [ADR-0007](docs/decisions/0007-background-voice-and-server-history.md) and
[ADR-0011](docs/decisions/0011-manual-refusal-and-form-memory.md).

Diagnostics and background checks open from the secondary More options menu;
the connected server header owns the visible Disconnect action.

## Known decomposition work

`MainScreen.kt` now owns only the top-level scaffold and status surfaces.
The bottom input-volume shortcut is a UI slot rendered by both voice bars. It
edits only the existing `VOLUME` preference and shares the settings slider and
commit path; popup state and positioning are owned by the shortcut component.
Connection, connected-session, channel, participant, microphone and diagnostics
surfaces live in focused files under the same `ui` package, each below the
preferred 300-line review boundary.

`TeamSpeakService.kt` owns the Binder, routing entry points and component wiring.
Participant playback settings, sound cue dispatch, notifications, network
observation, power control and persistent diagnostics live in collaborators. `ConnectionCoordinator`
owns the connection/reconnect state machine and bounded switch checks behind
the JVM-tested `ConnectionCoordinatorHost` seam.

The next-phase features add `InviteEntry` and dedicated invite dialogs,
`LocalMicrophoneTrial` around a metering-only capture path, and guarded
listening controls shared by the compact and expanded notification. The
existing activity/service/coordinator only route intents, lifespan events, and
approved requests to those boundaries.
See [ADR 0037](docs/decisions/0037-invites-local-microphone-trial-and-notification-playback.md).

The remaining first-party files near or above the preferred 300-line review
boundary have been assessed as follows. Vendored RNNoise sources are excluded
from this project-specific decomposition policy.

| File | Current responsibility assessment | Planned extraction |
| --- | --- | --- |
| `MainActivity.kt` | Above the boundary: lifecycle, permissions, intent and binder wiring; previews, capture UI and action validation are separate | Move connection-entry permissions and dispatch into a lifecycle-aware helper before extending that flow |
| `AppSettings.kt` | Above the boundary: manages the settings destinations and builds overview summaries. The detail pages own their individual controls | Move the overview summaries and rows to a focused composable before extending the settings hierarchy. Preserve saved navigation and guide anchors during that extraction |
| `ConnectionCoordinator.kt` | Above the boundary: attempt orchestration, session listener, switch liveness and binder-facing entry points | Extract the session listener/event handling and network liveness bookkeeping next |
| `TeamSpeakService.kt` | Above the boundary: binder, routing glue and component wiring. Session participant-audio preferences and feedback dispatch now live in dedicated collaborators | Extract remaining binder-facing audio controls separately when this responsibility grows |
| `OpusAudioPlayer.kt` | About 300 lines: playback lifecycle, admission and bounded worker scheduling | Keep public entry points compatible; if the file grows, extract worker scheduling into a collaborator, then validate admission and lifecycle tests before moving other responsibilities |
| `EarconPlayer.kt` | Above the boundary. Owns cue scheduling, warm-track keep-alive, PCM playback and track routing checks | Extract track route confirmation and warm-idle keep-alive together if playback grows. Preserve the player entry points and verify the existing route, mute, warm-reuse and PTT regressions during extraction |
| `OpusMicrophoneCapture.kt` | Near 300 lines: capture lifecycle/worker glue; DSP assembly, gain, gate/onset and session queue now live in `MicrophoneCapturePipeline`, `MicrophoneFrameProcessor`, `VolumeGate`, `CaptureVoiceBuffer` | Keep lifecycle cohesive; extract AudioRecord construction if device-specific setup grows |
| `Ts3jSessionClient.kt` | Above the boundary: connection, disconnect and bounded control checks. Voice forwarding lives in `Ts3jVoiceReceiver` and snapshot mapping in `Ts3jEventAdapter` | Keep per-socket voice state in the receiver |
| `AudioDeviceRouter.kt` | Slightly above the boundary but still one cohesive routing responsibility | Extract device classification only if routing families or platform branches grow |

The audio upgrade has completed the narrow playback output-control extraction
in phase A1, independently of the broader coordinator work.
The remaining general extraction order is the coordinator's
listener/event handling, then protocol failure adapters. Each step must
preserve the public service
binder and protocol facade, session-generation rejection of stale callbacks,
the bounded audio queue, and existing test fixtures. This avoids combining a
large structural change with the outstanding M10 physical-device acceptance
matrix.

For capture release, keep the failure conversion in the shared session audio
boundary. A failed release must not start a new attempt or skip playback and
routing cleanup. Validate this transition before moving listener or recovery
ownership out of the coordinator.

The recovery worker retains a same-epoch loss reported during a connection
attempt. It consumes the loss after success or releases its slot atomically.
The listener's immediate transmit fence is epoch-bound; waiting for capture or
playback resources to stop is serialized with attempts on the session mutex.
This leaves the existing listener and liveness extraction order in place.

Channel readiness and channel moves share the TS3j FIFO submission lock with
text and control commands, but they use their own bounded command lane. The
deadline covers submission and the reply together; a move with no confirmation
is not retried or used to synthesize a new channel snapshot. The coordinator
reconciles against server snapshots for the same listener and session only.

The local microphone trial retains its input ownership until the source closes
successfully. A floating overlay may be displayed without ownership, but voice
mode selection and capture both consult the release state. The capture worker
rechecks before hardware start and does not enable the send gate if the trial
still owns the input.

Document saving stays outside Activity wiring and server transport. A dialog
owns a verified download until it launches a destination picker; the retained
document saver then owns the file, request ID and result across recreation. A
production channel or attachment handle keeps its original channel/session
validity check. Destination write failures may leave a partial document, so
retry uses a new destination rather than deleting or rewriting that URI.

## Compatibility and release scope

The release APK keeps ini4j's reflection graph, including SPI parser, builder and
formatter constructors. `Ts3IdentityCodec.decode` calls ts3j's `LocalIdentity.read`
before the network connection; ini4j resolves these helpers through `ServiceFinder`
and `Class.newInstance`. Keeping only the directly referenced `Ini` class does not
make the reflective implementations reachable to R8.

`app/src/releaseSmokeTest` is an independent test source set compiled by
`tools/check-release-identity.ps1`, not by the application build. It loads the
already-minified APK on ART to verify identity and INI roundtrips without changing
production reachability, storage or network behavior. This packaging regression
complements JVM tests and device connection acceptance; see
[the issue #3 report](docs/testing/ISSUE_3_RELEASE_IDENTITY_FIX.md).

The app exposes a single active TeamSpeak session. 1.3.0 adds
channel file transfers and same-session attachment downloads, local chat history and
connected floating PTT to the existing update, diagnostics and identity backup
workflows. Uploads, server administration and multiple active sessions remain out
of scope. The protocol still pins `ts3mobile-1`; bounded retries for recognized
handshake failures do not replace the transport dependency. The [release index](docs/release/README.md)
records signing, exact-artifact and device evidence; [ADR-0021](docs/decisions/0021-stable-release-acceptance.md)
preserves the first stable release decision.

## Channel and private text

`Ts3jTextMessageMapper` safely decodes incoming maps without using throwing
upstream getters. `Ts3jTextCommands` uses the pinned encoder and FIFO queue,
a per-socket submission lock shared with channel moves, a monotonic operation
budget and tracked, interruptible socket work. The facade captures its socket
before dispatch and checks generation, socket identity and application context
before enqueueing. Unknown never implies that the server did not process text.

`SessionChatController` captures a client and `ChatBinding` before launching work;
`ConnectionCoordinator` forwards only its active listener/attempt and updates
channel and participant context. Text waits do not acquire the global session mutex. ChatStore
owns immutable StateFlow snapshots, at most 20 conversations, one global pending message,
per-conversation drafts/read positions and shared count/UTF-8 budgets.
`PrivateChatDirectory` resolves exact UIDs against the current attempt snapshot;
missing UIDs use attempt/client-occupancy keys that expire at attempt end.
`ChatRetentionPolicy` evicts globally by sequence while preserving pending rows.
Private submissions capture their target before dispatch, so selecting another
conversation cannot redirect a queued send. The manual scope survives ordinary
reconnect, while attempt IDs reject stale callbacks within that scope. Manual
connect, exit and terminal failure clear content synchronously. Own echoes cannot
confirm a command and do not add duplicate outgoing rows. Missing channel fields
stay explicitly unknown rather than using the receive-time channel.

The binder exposes draft, submit and visible-position actions plus a separate
chat StateFlow. Activity collects this state without putting it in MainViewModel,
SavedState or the optional archive. Focused ChatPanel/ChatComposer/ChatMessageRow
components own presentation; explicit SessionTab values preserve exhaustive
navigation. Only tab choice, numeric conversation IDs and scroll metadata use saveable UI state.
`ChatSessionState` owns the saveable providers outside the conditional main tabs.
An opaque random `ChatState.sessionToken` namespaces each manual session across
service instances; reconnect retains it. Conversation views restore a numeric
message-sequence anchor and offset, so hidden retention eviction cannot silently
restore an unrelated index. Hidden chat stays uncomposed and does not mark read.
See [ADR-0022](docs/decisions/0022-session-scoped-chat-navigation.md).
Closed conversation scroll buckets are removed, including after state recreation. See
[ADR-0013](docs/decisions/0013-bounded-channel-text-chat.md) for deadline, privacy
and decomposition boundaries and [ADR-0014](docs/decisions/0014-session-owned-private-conversations.md)
for identity mapping and conversation limits.
User-list row keys use client IDs so simultaneous clients sharing a stable UID
remain separate rows; identity-based audio preferences retain their existing meaning.

Default-off `ChatHistoryController` sits beside the service chat, not inside its
pending/read/draft state. It archives bounded batches of eligible text using the
attempt's captured endpoint and local identity UID. Opt-out and deletion invalidate
queued and in-flight tickets before the encrypted DataStore transaction. Settings
reads a separate offline view bound to the current identity revision. See
[ADR-0042](docs/decisions/0042-opt-in-local-chat-history.md).

`pokeClient` and `onPoke` are separate typed ports for `clientpoke` and its incoming
event. They share captured-socket validation and the bounded message-command
executor with text. A captured `PokeRecipient` includes scope, attempt, client ID
and stable UID; the store rechecks it before claiming, and the facade checks again
before queue ownership. `ChatMessageType.POKE` distinguishes retained poke rows
without duplicating chat state or drafts. A single notice ID references the latest
retained incoming poke; dismissal cannot clear a newer notice. PokeSendDialog uses
non-saveable local state, and PokeNoticeDialog releases PTT. See
[ADR-0015](docs/decisions/0015-bounded-client-poke.md) for scope and decomposition.

## Microphone processing and volume gate

ADR-0016 adds service-memory microphone controls without a protocol wire change.
The existing OpusMicrophoneCapture(context, onFailure) constructor remains available;
the new state callback overload and MicrophoneCapture port support lifecycle tests.
The capture worker processes 10 ms RNNoise blocks, then 20 ms gain/RMS gate/Opus.
VolumeGate uses 40 ms attack, 6 dB hysteresis, 300 ms hold and six 20 ms onset blocks.
CaptureVoiceBuffer keeps an open talkspurt through empty queues and drains a closed
gate's queued tail. It holds nine encoded blocks; overload drops the oldest.
Each capture owns its buffer/counters and identity-checked callbacks. Configuration
revisions reject in-flight old frames and reset partial PCM/onset; stop retires the
buffer permanently. Failure cleanup checks the capture generation before stopping.
Capture snapshots are queued under the lifecycle monitor and delivered serially
outside it. Input preference changes are ordered separately and use the same
resource lock as recorder release.
SCO checks the live input on every positive read before releasing audio to Opus.
During an active session, capture teardown failures retain the microphone
foreground type until release. Session exit retries incomplete native cleanup
and can finish the service start while cleanup is deferred.

MicrophoneController follows capture for the foreground microphone type, and actual
buffer/gate sending for UI state. Silent gate listening remains an active microphone
use, with a persistent notification and Stop action. Reconnect cannot restart a
stopped microphone in the background. Settings do not activate capture and are
preserved across connection changes within the same service, not service recreation.
MicrophoneSettingsDialog owns gain/threshold/effect controls; narrow or large-font
mode selection uses a menu. Android AEC status is acknowledged by setEnabled and
readback, rather than inferred from isAvailable; platform AGC/NS are disabled when
controllable. OEM processing and real AEC effectiveness remain route/device dependent.

## Staged audio quality upgrade

[ADR-0018](docs/decisions/0018-staged-audio-quality-upgrade.md) and the
[audio design plan](docs/plans/AUDIO_QUALITY_UPGRADE_2026-10-24_ZH.md) track staged
implementation. A0 fingerprints and synthetic fixtures precede A1 continuity.
`PlaybackStreams` owns per-speaker receive, decode and mix. `PlaybackTimeline` owns
playback, recovery, drain and Bluetooth media keep-alive. `PlaybackFrameProgress`
maps the Android playback head to speech samples across padding and quiet periods.
`PlaybackOutputProfile` and `PlaybackRouteController` handle track sizing and route
approval around `AndroidPlaybackOutput`'s Android I/O.
Temporary starvation retains ordinary and standard Bluetooth media output for 60 ms
and started SCO output for 500 ms before draining. Standard Bluetooth media output
then stays open for eight seconds with a 50 ms silence cushion capped by the effective
buffer size. This covers a 40 ms mixer batch and one worker tick. The output retires on
route loss, expiry or a stalled silence write. Bounded writes fill the cushion across
partial writes. A zero write ends the current refill attempt while queued audio
still has time to play. Resumed speech starts a fresh write-stall budget.
The early becoming-noisy broadcast latches safety mute for a live Bluetooth track,
including warm media output and Bluetooth detected under the system route.
Playback diagnostics and reference audio count speech separately.
The Android Bluetooth call adapter serializes communication-route ownership across
service instances sharing the application AudioManager. Late cleanup only clears
the active owner's request. Legacy SCO balances the old start before issuing a new one.
Known-gap PLC is capped at three packets and 60 ms. Natural drain waits for accepted
speech using the unwrapped unsigned playback head. When a cold Bluetooth drain
first observes head progress, it sets a single new deadline from the remaining
duration plus 100 ms, capped at 500 ms. Completing threshold padding also
recomputes the budget from the accepted backlog.

Writes are nonblocking, retain partial blocks and check the timeout on stalls.
Route changes invalidate the producer's revision before retiring the previous track.
Track mute and platform audio calls run outside the playback lifecycle monitor.
The worker advances an absolute 10 ms media deadline across scheduler delays up
to 50 ms, with a minimum 1 ms wait during catch-up. Longer stalls rebase the
deadline instead of creating an unbounded catch-up loop. Rebasing every short
stall would slow PCM consumption and repeatedly exhaust the shared receive budget;
see the [1.0.0 playback regression](docs/testing/AUDIO_PLAYBACK_REGRESSION_2026-11-05_ZH.md).
Actual routed-device changes and preferred-device changes reset the output origin;
initial route discovery does not count as a route change. Focus callbacks belong
to their output generation. A timed-out worker prevents restart until retired.
Shared-media overload retires only the affected speaker's old generation and
preserves fresh input, with a 5 ms fade inside valid new samples.
Empty transport markers stay out of session frame counts, playback submissions
and invalid-packet totals. Payload length alone cannot identify DTX. On invalid
Opus input or a decoded length mismatch the jitter pipeline releases that frame,
increments `DECODE_FAILURES`, resets the decoder and fades in the next valid frame.
It keeps previously decoded PCM and queued input. Other decoder failures retain
the existing stream retirement path.

`GainEnvelope` applies float manual gain with a sample-rate-derived 20 ms ramp;
zero gain takes effect immediately. `MicrophoneFrameProcessor` branches gate RMS
before limiting, using equivalent saturated PCM16 levels for the existing thresholds.
`PcmLimiter` uses immediate peak attack, 5 ms hold, 80 ms exponential release and
a -1 dBFS ceiling. It buffers no PCM: additional algorithm delay and pending DSP
tail are both zero. Gate onset and output therefore share the same sample indices.
Configuration revisions clear onset, partial-frame and limiter state, retaining only
the gain envelope's current scalar for the next ramp. No old audio crosses revisions.
Each `PlaybackStreams` owns its mixer, per-client gain envelopes and bus limiter.
Fixed unity summation replaces count-based normalization: a silent extra route never
attenuates another voice, while loud sums share bus limiting. Overload can still
modulate quiet voices; limiter tuning and acoustics require physical acceptance.
See [A2 implementation and checks](docs/testing/AUDIO_A2_2026-10-24.md).

A3 adds an explicit development APM library, excluded from default builds.
Its standalone source release, Abseil and build tooling are pinned in
`tools/apm-experiment.lock.json`; an opt-in Gradle property connects verified Meson
static outputs to a separate JNI library. No complete call stack is imported.
`PlaybackTimeline` can publish only accepted post-mix/limiter samples to a session's
`RenderReferenceBuffer`, assembling 480-sample float blocks across partial writes.
The optional sink is null in the public player constructor. A capture subscriber
enables a 50-block reference queue; capture absence, overflow, flush, source gaps
and generation changes discard old history. DSP consumption is capped at five
blocks per tick; it never holds an AEC lock on the output worker.
`AndroidAudioClocks` adapts monotonic AudioTrack/AudioRecord sample clocks.
`ApmDelayEstimator` combines render presentation and capture age, bounds missing
clock estimates to 100 ms and distinguishes measured/estimated/unavailable timing.
`ApmExperimentWorker` serializes reverse/capture operations, resets on discontinuity
and rejects output completed under an obsolete generation. Persistent clock/reference
failure, three consecutive >5 ms ticks or native errors request an explicit baseline
restoration callback; failed baseline initialization propagates. Policy changes
cannot automatically reenable the experiment or start a microphone.
The policy requires calibrated capture and disabled controllable platform effects;
Bluetooth/unknown routes are refused. APM NS and RNNoise are mutually exclusive
within this experiment, and AGC1/AGC2 remain off. Float APM output can use the same
manual-gain/gate processor, preserving the pre-limiter branch without PCM16 rounding.
`ApmCapturePipeline` assembles those outputs into 20 ms frames and clears old
partials/onset on revision, fallback or processed-generation changes. AEC/NS intent
changes require an explicit processor rebuild; no service integration is enabled.
See [A3 scope and evidence](docs/testing/AUDIO_A3_2026-10-24.md).

Live APM capture integration and physical acoustic acceptance remain pending.
The AudioRecord clock adapter is not enabled in the current capture loop. Real
route/effect control and capture/render mapping still require device verification;
controllable AEC/NS paths must not be stacked.
Adaptive AGC remains disabled until the existing volume-gate semantics can be
preserved. Device acoustics and power require later physical acceptance.

The narrow playback-output extraction is independent of the broader coordinator
extraction listed above. DSP, output clocks and bounded reference
queues stay in audio-opus. The service retains lifecycle/settings orchestration;
public protocol ports, persistent settings and capture defaults are unchanged.
See the [A0/A1 execution record](docs/testing/AUDIO_A0_A1_2026-10-24.md) for offline
evidence and uncompleted baseline/device acceptance items.

### Pinned Opus source build

A4a replaces the 1.3.1 Prefab dependency with official Opus 1.6.1 sources.
`opus-source.cmake` reads the archive URL/hash from `tools/opus-compat.lock.json`,
verifies it through CMake FetchContent and links one static codec into ts3opus_jni.
An optional `opusSourceArchive` Gradle property accepts a local archive with the
same mandatory hash. Source build options are centralized in `opus-options.cmake`:
float codec, hardening on, DRED/deep PLC/OSCE and custom modes off. The codec is
optimized in Debug as well as Release. JNI exports stay visible while static
dependency symbols are hidden; the shared library uses 16 KiB LOAD alignment.
No public protocol or encoder control changes accompany the library upgrade.

`tools/check-opus-compat.py` builds independent host 1.3.1/1.6.1 test binaries and
checks four-way encoded-packet compatibility. Android tests decode the same hashed
mono/stereo/music/DTX/duration fixtures with the original Prefab baseline and the
new production JNI. A separate probe loads the actual minified APK's native
encoder/decoder methods without changing R8 reachability. Runtime evidence names
the tested ABI; cross-compilation alone does not establish other-device behavior.
See [A4a execution record](docs/testing/AUDIO_A4A_2026-10-24.md).

### Bounded receive scheduling

`VoiceReceiveQueue` validates real Opus framing before admission. Enqueue and dequeue
enforce a monotonic residence bound of 120 ms, or 150 ms when Bluetooth is expected.
Its 256-packet guard remains a memory limit. `ReceiveMediaBudget` issues per-client
leases that follow the original arrival time. The worker accepts negative computed
ages when its time snapshot precedes a concurrent arrival. Expiration releases
the individual input lease and preserves other media from the same talker.
The leases follow input, pending packets and decoded PCM; moving a packet cannot
renew its budget.
Samples release incrementally when read for the mix. Each client is limited to
240 ms, 96 packets and 120 KiB; global encoded reservation is 512 KiB with at most
64 tracked clients/decoders. Input payloads are copied after inspection.
Overload may invalidate a talker's generation. Still-fresh packets retain their
original arrival through transfers and readmission.
The later per-talker jitter pipeline separately expires pending packets and decoded
PCM older than 360 ms.

`AdaptiveJitterDelay` uses a 64-observation window of continuous, equal-duration,
non-uncertain arrivals, a high quantile and 10 ms target steps. Stable decreases
require 128 valid observations; loss/DTX/discontinuity do not train the estimator.
Targets normally apply at the next talkspurt. At an explicit empty-PCM gap,
an increased target permits one 10 ms rebuffer per missing sequence, bounded at
120 ms. `ReceivePolicy(adaptive = false)` retains fixed 60 ms comparison/rollback.
Standard builds perform no sample stretching. A Debug-only candidate, enabled
with `-PdynamicSpeechPlayoutExperiment=true`, applies small waveform-matched
splices to decoded voice before per-participant mixing. It only expands near an
observed single-packet gap, uses a fixed 10 ms output tick, and returns extra
delay gradually when valid speech has buffered. Lease expiry, codec fallback,
and capture remain unchanged. See the [dynamic playout experiment](docs/testing/DYNAMIC_SPEECH_PLAYOUT_2026-11-30_ZH.md).
`ReceiveDelayProfile` keeps jitter target bounds together. Voice playback settings
persist the Balanced (60 ms initial, 40–120 ms) or Stability first (90 ms initial,
70–160 ms) choice in the application-owned playback DataStore. The service reads it
before starting each playback worker. A saved change within a connection invalidates the
old receive queue and resets the streams and output on the existing worker without
restarting the transport, capture or routing. Diagnostics record the effective profile
when playback starts and when the worker applies a switch. Without a saved choice,
playback uses Stability first; saved selections and DSP bounds are unchanged.
Bluetooth defaults to the standard AudioTrack performance mode with 160–240 ms
of requested capacity, or the platform minimum when larger. Initial fill targets
40 ms using ready decoded PCM. A short talkspurt gets only enough trailing
silence during drain to cross the effective startup threshold. Android 12+ configures
and validates that threshold, falling back to the reported platform threshold or
effective buffer size before triggering output recovery. When both are known, their
minimum is the effective threshold. Android 8–11 use a smaller
effective buffer until the head starts moving. The system route can promote a low-latency track after detecting
Bluetooth. The route controller mutes the old track immediately and the worker
recreates it without invalidating capture. Bluetooth and automatic system routes
check the current output before each write, including retries and startup fill.
An explicit Bluetooth selection also requires the live output port ID to match
the selected ID. Type and ID come from the same routed device observation. An
unconfirmed track waits silently for the selected port. Once confirmed, a different
port triggers safety mute even if both devices use the same Bluetooth profile.
System routing does not pin a port. IDs are transient and never persisted.
Only readiness probes on these routes may reuse an approval for up to 8 ms.
Callbacks and generation changes still force a fresh check. If the route becomes
unknown during a write sequence, that track stays muted until the worker discards
its pending samples. Initial Bluetooth confirmation can still wait up to five seconds.
`-PbluetoothStandardOutputExperiment=false` restores the
original Bluetooth track profile for device comparison.

On Android 8–11, the legacy SCO request flag and sticky connection state gate
SCO reuse. A pending request gets up to 1.5 seconds to connect, with PCM still
gated by live route checks. Android 12+ checks the communication device ID.
Cleanup releases the app's mode and SCO request. The legacy global SCO flag
is cleared only in communication mode.

An already-routed Bluetooth track that has accepted PCM but has not consumed its
first frame can wait up to 1.5 s from startup before a stalled write triggers
recovery. Short utterances also wait for startup before the ordinary drain budget
begins. The no-progress budget is 100 ms on ordinary routes and 500 ms on
Bluetooth after startup. It resets on head advance or a
successful write. A late tick makes a bounded non-blocking probe only with fresh
PCM; the expired unwritten suffix is counted separately and does not reset a
stall. Route invalidation, safety mute and write errors still take precedence.
`stop()` retires a worker for reuse; terminal `close()` seals future starts under
the same lifecycle lock. Session cleanup clears the Android route after confirmed
output retirement. If the stop deadline expires, it leaves route cleanup pending.
Terminal service destruction waits for capture and playback release before dropping
the route. A failed stop during reconnect goes through terminal cleanup and defers
the next connection until audio is reclaimed. Retirement reports diagnostics
after attempting native cleanup.

The Android playback worker requests audio thread priority and parks when it has
no output or media to process. Frame admission and invalidation wake it and
rebase the active tick deadline. An idle SCO release can be recovered before
creating the next protected track when the selected communication device still
exists. A failed request or a missing headset triggers route safety handling.
SCO capture uses its live post-read route observation and platform callback to
invalidate the same capture revision. The invalidation clears partial input,
processing history and queued send frames. A read spanning the observed transition
is discarded, and the worker requires a confirmed SCO route before encoding again.

The service renews a timed CPU wake lock during connected receive speech. Android
10+ also gets a low-latency Wi-Fi lock while the connected default network
advertises Wi-Fi and speech is playing. A VPN may advertise Wi-Fi in the same
capabilities snapshot. The service releases these speech leases when playback
enters Bluetooth media keep-alive and retries a transient Wi-Fi release failure
while the service owns the lock. With **CPU awake** enabled, the user-selected CPU lease
continues in connected idle and bounded recovery. Android controls when the Wi-Fi
lock takes effect, including screen and foreground requirements.

`ReceivePcmBuffer` holds leased complete decodes, preserving short tails and long
packets. The former integer-only FIFO is retired. Sequence wrap/deduplication and
late rejection remain; a completed talkspurt retains its sequence retirement floor.
PLC stays capped at three packets and 60 ms with no invented trailing PLC.
Native metadata uses `opus_packet_parse`, actual duration and `opus_packet_has_lbrr`.
FEC requires one known-length loss, next-packet arrival by the current deadline,
matching confirmed framing and actual LBRR. It decodes the missing frame then the
next packet normally once. Lack of redundancy uses PLC; attempts are not successes.
TS3 provides no media timestamp/framing guarantee, so default receive policy does
not infer lost duration from neighboring packet sizes; FEC remains gated off for
that unconfirmed case. The explicit fixed-framing port is validated with real
redundancy fixtures, without changing production encoder FEC/loss settings.

`ReceiveStats` stores bounded aggregate counts and maximum stage/combined ages,
including accepted output after partial writes. These measure application queueing,
not capture age, network transit or acoustic latency. No identity/PCM is logged.
See [A4b traces, parameters and limits](docs/testing/AUDIO_A4B_2026-10-24.md).

## Bookmarks, presence and channel discovery

The development branch adds a password-free `BookmarkConnection` context owned
by the coordinator. Live channel selections capture its manual-connection token;
the editor validates it and the real BookmarkVault checks it again inside its
DataStore edit, alongside the existing revision rules. Endpoint matching does
not resolve DNS aliases. The picker uses bounded local name/path results and
keeps the existing defaultChannelId schema. Ordinary manual/offline edits retain
their original behavior. Visible channel Join/accessibility actions share the
existing password and join path; the binder forwards the captured connection
token so stale UI cannot join a new server. See
[ADR-0024](docs/decisions/0024-current-connection-channel-bookmarks.md).

ADR-0017 fixes the current scope to recommendations 1/3/4. BookmarkVault has its
own DataStore ciphertext and Keystore alias. BookmarkCodec bounds and validates
schema/version/count/fields/IDs, strips passwords unless opted in, and compares
stable IDs/revisions on save/delete. BookmarkController serializes loading and
mutations. A corrupt personal archive remains on disk until the user confirms
clearing it. The clear transaction rechecks the current ciphertext before deleting
the key or payload and can also recover damaged DataStore preferences. Existing form,
history and identity formats/keys are unchanged; downgrade simply ignores the
new file. Form selection replaces endpoint-dependent fields; default-channel
parameters stay in memory unless explicitly saved in a bookmark. Initial connect
seeds the existing ChannelRestoreTracker; plain connections reset that target.

BookmarkDialogs coordinates the list, editor and delete confirmation without
owning persistence. BookmarkListDialog keeps Add outside its scrollable cards;
BookmarkCard separates Connect from its secondary-action menu. BookmarkEditor
groups basic connection fields and expandable optional settings, retaining their
values when collapsed. BookmarkDraft clears endpoint-scoped passwords and channel
selection on target edits before validation and saving; the vault never guesses
whether a password was re-entered. Storage, revision and live selection checks remain unchanged.

Offline channel lists use a separate encrypted DataStore and Keystore alias,
indexed by normalized address and port rather than bookmark ID. Only an explicit
save from a matching live session captures bounded channel IDs and paths. Offline
browsing does no network I/O and submits a manual channel ID, never a live token.
The lists can be forgotten per endpoint and are excluded from backup and transfer.
Unreadable channel archives can be cleared separately. A confirmed reset removes
the corresponding encryption key if the ciphertext still fails validation with a
permanent error. Temporary Keystore errors are ordinary read failures. On Android
8–11, an empty key lookup while decrypting existing data is ambiguous and can be
retried. Damaged Preferences
containers for microphone settings, appearance, playback, chat history,
offline channel cache, connection form and update channel are logged and
recreated with defaults. The channel password dialog holds its input in
composition memory. Connection, bookmark and invite password fields request
password input with autocorrect disabled.

SessionControlsController binds the actual Ts3SessionClient per attempt and
coalesces desired OwnPresence independently of frame/capture activity. AEC/gate
listening and idle PTT do not toggle protocol mute. Explicit OFF, missing permission
or microphone errors publish input mute; playback mute publishes output mute.
Permission results and foreground entry explicitly refresh the permission signal,
including idle PTT where capture state may not emit a change. Granting permission
clears permission errors without starting capture or clearing unrelated audio failures.
A binding lock and request revisions reject stale completion and replacement
sessions. Channel-details UI and service plumbing have been removed; the public
read-only protocol port remains for compatibility. Search is pure current-snapshot
filtering with up to 50 channels and 50 participants; resolving a user's channel
requires the current UID mapping.

BoundedSessionCommands is extracted from the existing text runner so presence,
channelinfo, text and poke share one claim/deadline/interrupt/FIFO implementation.
New protocol ports default to Unsupported. Model/config additions are defaulted
trailing fields; all consumers rebuild together, without a precompiled ABI promise.
MainScreenAppBar now owns the shared toolbar/menu, keeping MainScreen below the
preferred 300-line boundary. Bookmark, presence and discovery dialogs/controllers
remain separate from the connection coordinator and the activity/service wiring.

## Private message alert boundary

Accepted ordinary private TEXT advances bounded global/per-conversation revisions,
independent of message eviction and unread receipts. `PrivateMessageAlertObserver`
starts at a high water mark, uses fixed two-second windows and a synchronous
foreground barrier. Disconnect advances a generation even when StateFlow conflates
its pause/rebind updates. The first background summary alerts; subsequent updates
use onlyAlertOnce. `PrivateMessageNotifications` obeys permission/channel/DND policy.

`ChatNotificationRegistry` issues at most 16 random one-shot capabilities with a
five-minute monotonic expiry. Explicit immutable PendingIntent identity includes
only that token. Consumption and Compose both validate the manual session,
disconnect generation and conversation existence. A ViewModel-owned
`ChatNotificationEntry` handles cold/warm Activity entry and at most one request
before binding; explicit navigation supersedes it. Single-target selection settles
before mounting chat; summaries mount a restorable conversation list without
message geometry/read callbacks. See [ADR-0025](docs/decisions/0025-private-message-notifications.md).

## Subscribed microphone level boundary

`MicrophoneFrameProcessor.levelDb` shares the existing gate RMS definition; an
optional measurement for non-gated blocks cannot change gain/limiter/Opus output.
`MicrophoneLevelMeter` owns one scalar and closeable subscriptions, with 100 ms
monotonic publication limits and capture/processing/route revision barriers.
Capture stop and configuration/routing invalidation clear stale values before
late worker results can publish. No coroutine is created on the audio thread.

The application exposes a cold polling Flow that closes its adapter subscription
on cancellation. Only `MicrophoneLevelIndicator` collects it while started; levels
never enter `MicrophoneCaptureState`, whole-screen state or notification updates.
The tuning dialog uses normal PTT and an explicit current-channel warning, with
focus/disposal releases and a stop action for continuous/gated capture. See
[ADR-0026](docs/decisions/0026-live-microphone-levels.md).

## Portable identity backup prototype

The C1 prototype separates a bounded portable AES-GCM/PBKDF2 container from the
installation Keystore envelopes. The protocol codec adds only bounded identity
validation/summary, including private/public correspondence; cipher/KDF and
passphrase policy stay in app identity infrastructure. No import or replacement
UI is connected at this stage. A tested qualification model and a one-transaction
active/rollback/pending recovery contract precede C2 wiring; they cannot rely on
UI phase alone. See [ADR-0027](docs/decisions/0027-portable-identity-backup.md) and
[format v1](docs/IDENTITY_BACKUP_FORMAT_V1.md).

## Compatible local encrypted payloads

Identity/form/bookmark Vaults retain their DataStore names, fields, aliases,
serializers and transactions. `KeystorePayloadCipher` alone owns legacy v1 AES-GCM
layout; `AndroidKeystoreKeys` separates lookup from new-data generation. Existing
ciphertext reads fail on missing/unusable keys without creating an alias or
rewriting data. Context/default constructor entry points remain available, with
internal store/cipher injection for isolated tests. The portable password backup
format is a different boundary. See [ADR-0028](docs/decisions/0028-compatible-keystore-envelopes.md).


## Identity maintenance transactions (C2.1)

`Ts3MobileApplication` explicitly owns one `IdentityRepository` and `IdentityUseGate`.
Android components share them across instance replacement. `IdentityConnectionLease`
tracks epoch work before scheduling: handshake, reconnect, watch/probe, channel
operations, terminal cleanup and exit. Cancelled work retains its owner until it
actually finishes; all superseded owners count. Service destruction separately
retains ownership through asynchronous audio cleanup. Maintenance blocks connection
registration synchronously; terminal phase alone never grants maintenance.

`IdentityStore` keeps the legacy active field and cipher unchanged. Initial creation
runs inside the DataStore transaction; cancellation waits for acknowledgement.
Replacement writes active, verified previous rollback and pending plaintext digest
in one atomic transaction. Readback validates identity correspondence/digest and
clears pending. Restart validates pending active or restores a valid rollback;
corruption/key loss never generates a replacement. Unreadable blobs are retained
as evidence, not advertised as rollback. Physically unreadable Preferences fails
without resetting the file. Confirmations carry a state revision. Public observable
state contains summaries/fixed errors only. No UI replacement or SAF entry yet.

The legacy `IdentityVault.getOrCreate` signature is retained; identity read failures
now use fixed `IdentityOperationException` categories without provider causes.
See [ADR-0029](docs/decisions/0029-identity-maintenance-transactions.md) for that error
migration, cancellation and Android rejected-foreground-start requirements.


## Verified identity document export (C2.2)

The main menu opens a non-exported `IdentityManagementActivity` with FLAG_SECURE.
Its AndroidViewModel owns a small Main-thread `IdentityExportController`; only
summaries/status/opaque picker request ids enter observable state. Password inputs
use non-saveable Compose state and are cleared at submission. No SavedStateHandle,
persisted URI grant or plaintext temporary file. Rotation retains the private
operation; process recreation drops it and ignores orphan picker results.

Export reads existing identity under the Application repository lease and encrypts
on IO. A single picker slot remains reserved through cancelled/late callbacks.
`PreparedIdentityBackup` owns private arrays through writing/closing/reopening,
bounded read, GCM authentication and exact plaintext digest comparison. Only that
success publishes VERIFIED; all provider/write/close/readback failures publish
UNVERIFIED with no provider cause. A cancelled worker owns its cleanup until it
actually returns. No arbitrary document deletion and no cloud durability claim.
The test provider is Java in the separate Android instrumentation APK only and has
no dependency on the target APK or its Kotlin runtime. See
[ADR-0030](docs/decisions/0030-verified-document-backups.md).


## Confirmed identity restore (C2.3)

The private identity Activity presents direct backup and restore actions with
on-demand password dialogs. The previous-identity action is visible only when
a usable rollback exists. Failures and explicit replacement confirmation remain.
`IdentityRestoreController` owns one OpenDocument slot, an opaque operation id,
a private `ImportedIdentity` candidate and the comparison revision. Candidate
bytes are strictly UTF-8 decoded and inspected after bounded container/KDF checks
and authentication. Passwords/candidate bytes never enter observable/saved state.
Preflight changes no active identity. Confirmation delegates to the existing
Application repository transaction; BUSY/stale retains the candidate but requires
refreshing the displayed comparison and another explicit confirmation. Rollback
previews the latest verified previous identity under the same revision/gate rules.

The commit worker owns candidate cleanup through durable acknowledgement even
when the ViewModel disappears. A completion refresh re-reads authoritative state;
new Activities always load the repository. No auto-connect. Existing unusable keys
and physical Preferences corruption are never reset; external backups can restore
on another fresh installation. Real independent test aliases/stores and resolver
streams exercise import, wrong-password preservation, confirmation and rollback.
See [ADR-0031](docs/decisions/0031-confirmed-identity-restore.md).

The gated desktop preview uses the same slot and ownership transaction with a
different read source. A byte-bounded reader and JVM single-section adapter give
ts3j only normalized identity material. See [ADR-0040](docs/decisions/0040-desktop-identity-input.md).

### Floating PTT and Debug qualification

The separate Debug local-only lab never encodes or sends voice. Connected floating PTT
separates overlay display intent (`FloatingPttLifecycle`), microphone foreground
eligibility (`ConnectedPttPreparation`), and bounded capture (`FloatingPttPresses`,
fenced by connection and channel). Idle listening in the same session and channel no
longer removes the overlay after five minutes or when the launching background
Activity is destroyed; hard capture caps (60 s press, 5 min continuous/gate) stop and
release the microphone while leaving the overlay visible and idle. A View window
visibility callback reporting occlusion suspends capture without closing the overlay.
Android can hide overlay surfaces behind system UI such as permission prompts without
sending that callback. Continuous and gate modes can keep capturing and sending until
the capture cap or an explicit stop in that case. Screen-off / lock hides the
overlay and suspends capture (restoring on `ACTION_USER_PRESENT` while still in the
same session and channel, or degrading to listen-only after 10 minutes locked or on
revocation/reconnect), unexpected detachment allows at most one bounded reattach before
falling back to notification recall, and platform microphone revocation or real
reconnects degrade the overlay to an explicit listen-only / tap-to-restore state backed
by the visible private entry. The overlay stays listen-only through automatic channel
restoration. It closes when the final channel differs from the pre-loss channel.
Lifecycle transitions record only closed numeric codes
under `FLOATING_PTT_EVENT`.
`MicrophoneController` still owns acquisition and release, and `MicrophoneVoiceSource`
checks ownership before and after pulling a frame. Both variants share the overlay; a
private settings activity owns manual preparation and notification recall. The optional
local preference also permits preparing on user departure from the main screen or
floating PTT settings, then showing only after that activity stops. The preference
cannot start capture.
While a connected overlay is armed, `FloatingPttSpeakerActivity` tracks the last
nonempty channel voice frame per client. The host renders recent IDs against the
current channel membership rather than treating snapshot talking flags as live.
Whispers are excluded and disarming clears the in-memory tracker. The two
device-local styles share the appearance selector's radio cards and retain the
existing preference key. Both styles share the hold target, drag handle, and
expanded mode controls without changing the microphone lease or the debug lab.
The expanded connected speaker strip uses one height for idle and active
states; it lays out up to three names and reserves space for the overflow count.
Ordinary Release has no
local recorder, lab service or exported lab entry. No new audio or network path.
See [ADR-0041](docs/decisions/0041-floating-ptt-platform-gate.md).

Feature help is opened explicitly from Settings → Help and about; there is no startup prompt.
Settings topics highlight native rows directly in Settings. The spotlight blocks off-target taps
but lets the highlighted controls follow their native actions. Offline topics do not attempt session
routes. The selected help topic survives Activity recreation without being written to preferences.
