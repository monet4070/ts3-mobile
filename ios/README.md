# TS3 Mobile for iOS and iPadOS (Stage 1 Alpha)

Native Swift 6 / SwiftUI client built on top of the self-owned Rust TS3 protocol core (`Ts3CoreFFI.xcframework`) and pinned `libopus` 1.6.1 (`Opus.xcframework`).

## Architecture

- `Sources/Ts3CoreBindings`: UniFFI-generated Swift bindings (`ts3_ffi.swift`) with full Swift `Task.cancel()` integration plus cross-platform helpers (`parseChannelAttachment`, `formatChannelAttachmentMessage`, `parseChannelSpacer`, `classifyVoiceReadFailure`), backed by `Ts3CoreFFI.xcframework`.
- `Sources/Ts3AudioKit`: Native `libopus` 1.6.1 wrapper (`OpusVoiceEncoder` / `OpusVoiceDecoder` / packet parser + FEC/PLC), 16-bit sequence unwrapper, adaptive per-speaker jitter buffer (`TalkerJitterBuffer`), multi-speaker mixer with Priority Speaker -10 dB ducking & `-1 dB` peak limiter (`ParticipantGainMixer`), `PcmFrameAssembler`, and `AppleVoiceAudioEngine` (`AVAudioEngine` + `AVAudioSourceNode` + iOS `AVAudioSession` `.playAndRecord` / `.voiceChat` hardware AEC/NS/AGC + speaker/earpiece/Bluetooth routing).
- `Sources/Ts3SessionKit`: `SessionCoordinator`, `VoiceSessionBridge` (direct audio callback routing without `@MainActor` hops), epoch-gated `ReconnectEngine` (stopping immediately on `3329` ban/auth failures and honoring network handoff clones-limit waits), `IdentityBackupCodec` (byte-for-byte compatible `TS3M-ID-BACKUP` AES-256-GCM / PBKDF2-HMAC-SHA256 container via Apple `CryptoKit`/`CommonCrypto`), `ServerBookmarkStore` (Keychain-isolated passwords), `VoiceReadFailureGate`, `DiagnosticJournal`, `NWPathMonitor` handoff probing, and `KeychainIdentityStore`.
- `Sources/Ts3MobileAppCore` & `App/`: Full Stage 3 SwiftUI iPhone & iPadOS application:
  - Server bookmark manager (Keychain-isolated passwords) and quick connect;
  - `IdentityManagerSheet` (Keychain identity, async cancellable PoW security improvement with live progress, desktop `.ini` import, and Android-compatible encrypted `TS3M-ID-BACKUP` export/import);
  - Adaptive `NavigationSplitView` (iPadOS) / `TabView` (iPhone) shell with hierarchical `ChannelTreeView` (Spacer rendering, password channels, temporary channel creation, channel info), `ParticipantDetailSheet` (client info, 0–200% local volume & mute, private message, poke, UID-verified moderation), `ChatPanelView` (channel/private chat, poke alerts, `ts3file://` attachment downloads), `ChannelFilesView` (browse, mkdir, streaming upload/download with progress, staged overwrite, delete), `VoiceDockView` (PTT / VAD + sensitivity, mute/deafen/away, Speaker/Earpiece), and high-contrast `CarModeView`.

## Building Native Artifacts & Running Tests

For weak-network playback, run `swift test --filter WeakNetwork` in `ios/`
after syncing the frameworks. The tests cover reordered end markers, late
frames after concealment, malformed input, mixed packet durations and speaker
ID reuse. A three-hour virtual clock exercises eight sequence wraps using the
pinned Opus decoder. This test runs on macOS without speakers or a live server.

From the repository root on macOS (requires Rust 1.91+ with Apple targets and Xcode):

```sh
# 1. Build & sync 3-slice Ts3CoreFFI.xcframework + pinned Opus 1.6.1 Opus.xcframework
./ios/scripts/sync-xcframeworks.sh

# 2. Run native macOS Swift 6 unit & integration tests (exercises real libopus 1.6.1 + Rust FFI)
(cd ios && swift test)

# 3. Compile & link the iOS/iPadOS app for arm64 device and simulator
xcodebuild -project ios/Ts3MobileiOS.xcodeproj -scheme Ts3MobileiOS \
  -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO build
xcodebuild -project ios/Ts3MobileiOS.xcodeproj -scheme Ts3MobileiOS \
  -destination 'generic/platform=iOS Simulator' ARCHS=arm64 ONLY_ACTIVE_ARCH=YES CODE_SIGN_IDENTITY=- build
```

## Deploying to a Physical iPhone or iPad

1. Run `./ios/scripts/sync-xcframeworks.sh`.
2. Open `ios/Ts3MobileiOS.xcodeproj` in Xcode.
3. Select your Apple Development Team under **Signing & Capabilities** for the `Ts3MobileiOS` target.
4. Connect an iPhone or iPad (iOS 16+ / iPadOS 16+) and press **Run**.
