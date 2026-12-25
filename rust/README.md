# TS3 protocol core for iOS and iPadOS

**Internal Alpha.** Android continues to use TS3j. The four Rust crates build
independently of Gradle. See [ADR 0050](../docs/decisions/0050-rust-protocol-core-and-ios-client.md).

## Workspace Crates

- `crates/ts3-crypto`: Pure-Rust cryptographic primitives (`p256`, `aes`, `eax`, `curve25519-dalek`, `sha1`, `sha2`, `md-5`, `num-bigint`), TeamSpeak P-256 identity INI/DER codec, desktop INI normalization, cancellable PoW security level improver, `INIT1` RSA puzzle solver, Ed25519 license-chain derivation, AES-128-EAX 64-bit MAC packet cipher, and memory-safe QuickLZ level 1/3 decompressor.
- `crates/ts3-wire`: Sans-IO codec and async Tokio UDP transport implementing 5-step `INIT1` + legacy (`initivexpand`) and modern (`initivexpand2` + `clientek`) handshakes, reliable `COMMAND`/`COMMAND_LOW` fragmentation/reassembly & ACK retransmission, monotonic keepalive, transient routing error tolerance, and Issue #36 voice rollover and legacy Opus bundle handling.
- `crates/ts3-session`: High-level session client aligned with Android's `Ts3SessionClient` contract: canonical `SessionSnapshot` store, channel tree flattening, single in-flight reliable command turn, bounded server-confirmed disconnect, read-only liveness probe, text/poke/presence/moderation commands, and TCP channel file / server icon / own avatar transfers.
- `crates/ts3-ffi`: UniFFI proc-macro facade exporting Swift (and future Kotlin) async APIs, foreign callback listener (`FfiSessionListener`), and non-blocking Opus voice submission.

## Local verification

Use Rust 1.91 or later. The four packages inherit the workspace minimum, which
accounts for the locked UniFFI binding generator dependencies. Run these commands
from the repository root. The audit step requires `cargo-audit` and a RustSec
advisory database.

```sh
cd rust
cargo fmt --all --check
cargo check --locked --workspace --all-targets --all-features
cargo clippy --locked --workspace --all-targets --all-features -- -D warnings
cargo test --locked --workspace --all-features
cargo audit
```

The [CI workflow](../.github/workflows/rust.yml) also builds and links Swift on
macOS. With dependencies cached, the Cargo checks and tests support `--offline`.
All protocol tests use fixed vectors or local UDP/TCP peers.

- `ts3-wire/tests/legacy_opus_bundles.rs` uses the same two synthetic
  [SDK fixtures](../ts3-protocol/src/test/resources/fixtures/) as Android.
  Run `cargo test --locked -p ts3-wire --test legacy_opus_bundles` from `rust/`
  in a checkout containing both TSV files. No JVM or Android SDK is required.
- The UniFFI voice test and Swift runtime check verify that an encrypted bundle
  spanning 65535, 0, 1 is followed by an empty marker at 2. Together they count
  as two received datagrams and four callbacks.
- `cargo test --locked -p ts3-session --test voice_receive` exercises the UDP
  receive buffer with 546- and 5,122-byte synthetic bundles, repeated bundles,
  reordered plaintext, invalid packets and a subsequent liveness probe.
  The Swift runtime check repeats these cases
  and compares callback bytes, sequence numbers, diagnostic codes and counters.
- `cargo test --locked -p ts3-session --test network weak::` covers burst loss,
  duplicate and reordered datagrams, speaking through a temporary outage and
  source port change, and stale PONGs. Run
  `cargo test --locked -p ts3-session --test network accelerated_impaired_voice_soak -- --ignored`
  for 131,072 frames and two sequence wraps against the local relay. No official
  server is needed. The [iOS tests](../ios/Tests/Ts3AudioKitTests/) separately
  exercise real Opus playout with a virtual clock.
- `ts3-session/tests/regressions.rs` covers cancellation, late replies, ID reuse,
  channel changes, self-leave, reordered login, overlapping logins and queue limits.
- `ts3-session/tests/file_transfers.rs` checks transfer IDs, early rejection, EOF,
  status-only completion, failed installation, rollback and concurrent replacement.
- `ts3-ffi/tests/voice_and_privacy.rs` checks submitted voice data and end markers
  against the sender's packet sequence, plus redaction of Rust debug output.
- `ts3-crypto/tests/hardening.rs`, `ts3-wire/tests/hardening.rs`,
  `ts3-session/tests/hardening.rs`, and `ts3-ffi/tests/hardening.rs` cover
  QuickLZ/DER/license-depth caps, strict ASCII command tokenization and full TS3
  escape handling, out-of-order parse isolation, unencrypted ACK / post-key
  `Step127` rejection, bounded handshake retries and cancellable RSA puzzles,
  command ACK-timeout teardown, upload EOF-vs-status races, partial upload
  cleanup, voice-path lock isolation, event-channel headroom, and FFI callback
  isolation, task cancellation, retain-cycle release, and PII debug redaction.
- `ts3-wire/tests/modern_login.rs` runs the private handshake engine with a fresh
  ephemeral keypair shared by the test peers. The mock checks the client proof,
  decrypts `clientinit`, returns `initserver` and answers an encrypted subscription.
  This exercises sequencing and the cipher transition. A separate two-client
  test covers independent login on an official TS3 3.13.9 loopback server.
- `ts3-session/tests/network.rs` and `ts3-session/tests/server_retest.rs` test
  packet loss, retransmission, UDP source port changes, watchdog expiry, and
  optional live official-server protocol/TCP-avatar/moderation/anti-flood audits.
  The optional server probes and accelerated sequence rollover test have
  [reproduction steps and evidence](../docs/testing/RUST_PROTOCOL_ALPHA_2026-12-22_ZH.md).
  The server probes require a dedicated, already-running loopback instance.
  They generate disposable identities and accept no host or password settings.

## Integration and migration

- `WireTransport` now suppresses recent duplicate voice and whisper datagrams
  before expanding bundles. It tracks up to 128 full-datagram fingerprints for
  two seconds per connection. Distinct packets are delivered in arrival order.
  `voicePacketsReceived` still counts all successfully parsed datagrams, including
  copies. Duplicates do not refresh the watchdog. Direct `WireCodec` callers
  continue to receive every decoded packet.
- Only a PONG for an outstanding PING updates the RTT and connection activity.
  A matched reply also retires older probes in send order, even across ID wrap.
- `WireTransport` delivers one voice event per segment. Swift and session callers
  require no changes. Direct users of `WireCodec::decode_server_datagram` or
  `decode_server_voice_body` still receive one packet per datagram. A recognized
  bundle retains its count byte. Call `packet.dispatch_frames(header.flags, deliver)`
  once with the original upper-nibble flags before decoding audio. Ordinary packets,
  whispers, music and end markers each produce one callback.
- `WireCodec::decode_server_datagram` and the UDP receiver enforce a 2,048-byte
  limit including the server header. After login, only a complete, validated
  legacy Opus Voice bundle may exceed it, up to 5,122 bytes. The receiver reads
  one extra byte to detect truncation. The body-only helper assumes the caller
  has already checked the datagram.
- Use `classifyVoiceReadFailure` for Swift diagnostics. Marker mismatches and
  invalid lengths previously reported as `voice_malformed` now emit
  `voice_session_marker_mismatch` and `voice_invalid_length`. Authentication
  failures still emit `voice_decrypt_failed`. The session reports
  `unsupported_codec` after successful wire decoding, so it does not increment
  `voiceReadFailures`. Rust voice frame debug output omits audio and identifiers.
- `FfiTs3Client.close()` is permanent. It stops dispatch, releases the listener
  once any running callback returns, and rejects subsequent logins. Construct
  a new client after closing. Use `disconnectBounded` to end a session and keep
  the same client and listener for another login.
- The generated Swift bindings forward `Task.cancel()` for every `async throws`
  method (including `connect`, file operations, and async identity helpers) as well
  as cancellable nonthrowing query/control/probe methods (returning safe
  `Unknown` / `Unconfirmed` / `false` / empty fallbacks without crashing `try!`).
  Teardown calls (`close`, `disconnectBounded`) remain uninterruptible so cleanup
  finishes reliably. A request that already reached the server can still take
  effect. Prefer `generateIdentityAsync` and `improveIdentitySecurityAsync` from
  SwiftUI so PoW hashing runs on Tokio's blocking pool and responds to
  `Task.cancel()`.
- `FfiConnectionStatus` now exposes structured `serverErrorCode` and
  `retryAfterSeconds` alongside expanded `FfiConnectionFailureCategory` variants
  (`banned`, `invalidPassword`, `serverFull`, `invalidNickname`,
  `versionRejected`) without exposing freeform server text. Each session binds
  its `hwid` to the active identity UID rather than a shared default constant.
  Multi-record DNS targets use RFC 8305-style Happy Eyeballs family interleaving
  and staggered fallback (stopping immediately on any explicit server rejection).
- `FfiTs3Client` adds non-blocking `isTransportConnectedSync()` and
  `transportDiagnostics()` telemetry (RTT, packet counters, retransmits, voice
  counters, IPv6 indicator), `expectedUid` verification on moderation and
  checked poke requests, and constant-memory streaming transfers
  (`downloadChannelFileToPath` / `uploadChannelFileFromPath`) with progress
  observers. Cancelled or timed-out directory listings drain only their own
  `(channel, path)` scope instead of locking out future listings for the session.
- `CallbackDispatcher` coalesces `SnapshotChanged` events to the latest state and
  protects critical `StatusChanged` / `OwnChannelMoved` transitions from eviction
  under backpressure.
- The transport ignores plaintext ACKs. A matching authenticated terminal result
  with a valid numeric ID also ends retransmission for a tagged session command,
  and legacy peers that never echo `return_code` may retire only the sole
  session-submitted command. An unrelated result cannot confirm delivery. The
  direct `send_command_acked` API still requires encrypted transport ACKs.
  `disconnectBounded` submits `clientdisconnect` over the full disconnect budget
  so plaintext ACKs do not cut short waiting for `notifyclientleftview`.
  Unconfirmed delivery past the ACK deadline closes the connection with
  `command_ack_timeout`.
- Rebuild the library and Swift bindings together. Existing voice methods remain
  best effort. Prefer `trySendVoiceFrame` and `trySendVoiceEndMarker` for immediate
  feedback. Both submit synchronously to the session's bounded transport FIFO.
  `queued` means accepted locally. `busy` means no admission and `closed` means
  there is no live transport. A queued frame never transfers to a new session.
- Client sequence numbers now start at 1 for each packet type and wrap to 0
  in the next generation. This also applies to direct users of `LocalCounter`.
  The default handshake sends TS3j's complete version profile. Its server-visible
  platform label is `Windows`, including for iOS builds. Supply a matching version,
  platform and signature together when overriding the wire profile.
- Session commands now request a terminal result with a per-session `return_code`.
  A mismatched code is ignored. Once a server echoes a valid code, untagged
  terminal replies are ignored too. Legacy peers without tags remain serialized.
  A caller timeout after submission returns `Unknown`. The next command can time
  out locally with `Busy` until the original terminal reply arrives or the session
  ends. Avoid automatic retries for mutations. Participant operations require a
  current UID. Queued channel text expires on leaving the original channel visit.
- A channel replacement needs directory and rename permissions. The client stages
  a non-overwriting upload, checks the listed size, backs up the original and
  installs only onto a free path. Add `ReplacementUnconfirmed` to exhaustive Rust
  file-error matches and `.replacementUnconfirmed` in Swift. Inspect the directory
  and any `.ts3m-backup-*` or `.ts3m-upload-*` entries before retrying. A lost
  connection or denied cleanup can leave temporary entries. TS3 renames cannot
  exclude other writers. Upload offers must include a positive server transfer
  ID and zero seek offset. Only the own-avatar transfer requests direct overwrite.
  New-file uploads attempt partial-file cleanup only after a payload write and a
  TCP failure or invalid TCP response. A server refusal, timeout or invalid offer
  does not trigger deletion of the requested path. A clean TCP EOF allows up to
  400 ms for a late refusal within the remaining budget. Later errors may be missed.
- Rust callers using the P-256 key types returned by `ts3-crypto` should also use
  `p256` 0.14. The TS3 identity bytes and packet formats are unchanged. The
  legacy and modern handshakes accept 10-byte and 54-byte beta values respectively.

## Building and checking Swift bindings

On macOS with Xcode, the iOS SDKs and Python 3, run from the repository root.

```sh
./rust/scripts/build-ios-xcframework.sh
./rust/scripts/check-ios-bindings.sh
./rust/scripts/check-swift-runtime.sh
```

The build produces `rust/target/ios-dist/Ts3CoreFFI.xcframework` and
`rust/target/ios-dist/swift/ts3_ffi.swift`. The build script runs
[the cancellation adapter](scripts/enable-swift-cancellation.py) on UniFFI 0.33
output. Regenerate both artifacts together. Review template or API changes if
the adapter stops the build. The check compiles and links the
[Swift smoke program](crates/ts3-ffi/tests/swift/Smoke.swift) for arm64 iOS and
arm64 Simulator using an iOS 16 deployment target. The runtime check executes
the same Swift sources on macOS, cancels a pending login and verifies the callback
sequence with a UDP echo peer and [voice fixtures](crates/ts3-ffi/tests/swift/VoiceFixture.swift). Release
acceptance still requires iOS hardware, audible duplex audio, physical network
handoff, longer soak tests and verification against other server versions.
