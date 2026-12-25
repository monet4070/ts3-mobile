# 0050: Build a self-owned Rust TS3 protocol core for iOS/iPadOS (and future cross-platform use)

**Status:** Accepted (internal Alpha)
**Date:** 2026-12-22

## Context

TS3 Mobile currently depends on `com.github.monet4070:ts3j` (a patched Java library) inside `:ts3-protocol` (see [ADR-0004](0004-take-ownership-of-ts3j-dependency.md)). Because TS3j and its transitive dependencies (`bcprov-jdk15on`, `dnsjava`, `ini4j`, `commons-lang`) require a JVM, the current codebase cannot produce native iOS or iPadOS builds.

At the same time, Android 1.5.0 is already stable and field-verified on TS3j with 59 protocol test suites and 8 regression-tested patches. Rewriting Android's production transport immediately would add unnecessary risk to Android releases before the new protocol core has been validated.

## Decision

1. **Keep Android's TS3j transport untouched for now.** Do not modify `:app`, `:audio-opus`, or `:ts3-protocol` production code as a prerequisite for iOS/iPadOS.
2. **Build a self-owned, clean-room Rust protocol workspace under `rust/`** targeting iOS/iPadOS (SwiftUI via UniFFI `XCFramework`) while keeping the session contract aligned with `Ts3SessionClient` so Android can optionally adopt it later via UniFFI Kotlin bindings.
3. **Own the wire protocol directly rather than wrapping `tsclientlib`.** TS3 Mobile relies on strict mobile invariants that are painful to bolt onto an opinionated third-party client library:
   - Issue #36 voice compatibility (independent voice/whisper counters, plaintext session marker validation, authenticated generation rollover recovery, legacy Opus `0x10` prefix normalization);
   - Single in-flight reliable command admission (`SessionCommandTurn`, [ADR-0049](0049-channel-voice-and-command-admission.md));
   - Bounded, server-confirmed disconnect (`clientdisconnect` + matching self `notifyclientleftview`, [ADR-0008](0008-task-removal-bounded-exit.md));
   - Transient UDP routing error tolerance during Wi-Fi/cellular handoff + read-only liveness probe ([ADR-0034](0034-session-bound-connection-monitoring.md));
   - Exact desktop INI identity normalization, PoW security level improvement ([ADR-0047](0047-identity-security-level-improvement.md)), and channel/avatar/icon TCP file transfers ([ADR-0046](0046-channel-file-and-avatar-uploads.md)).

## Workspace Boundaries

```text
rust/
├── Cargo.toml
├── crates/
│   ├── ts3-crypto/   # Pure-Rust crypto, TS3 P-256 identity INI/ASN.1, PoW, EAX, Ed25519 licenses, RSA puzzle, QuickLZ
│   ├── ts3-wire/     # Sans-IO & async UDP wire engine: headers, INIT1 handshake, fragmentation, ACK/resend, voice/whisper, command codec
│   ├── ts3-session/  # High-level session client, canonical snapshot store, single-command turn, bounded disconnect, TCP file transfers
│   └── ts3-ffi/      # UniFFI proc-macro facade exporting Swift (and future Kotlin) bindings
└── README.md
```

- Pure Rust cryptography (`p256`, `aes`, `eax`, `curve25519-dalek`, `sha1`, `sha2`, `md-5`, `num-bigint`, `zeroize`) avoids OpenSSL/BouncyCastle C cross-compilation overhead across Apple and Android targets.
- Rust debug formatting omits identity material, credentials, command parameters and file keys. Transfer keys and negotiated parameters use zeroizing storage. The caller still owns exported identity strings and must keep them out of logs.
- Production Rust code contains zero test-only branches; cross-verification vectors generated against the bundled TS3j artifact live exclusively in `tests/` modules.

## Verification Gates

- **M1 (`ts3-crypto`)**: Byte-for-byte cross-verification against the bundled TS3j JAR for identity INI import/export, public key DER, UID, PoW security level, `Ts3Crypt::hashPassword`, ECDH/Ed25519 `cryptoInit` / `cryptoInit2`, `PacketTransformation` AES-128-EAX encrypt/decrypt, license chain key derivation, and QuickLZ decompression.
- **M2 (`ts3-wire`)**: Full offline mock-server handshake (`INIT1` steps 0–4 + `initivexpand` & `initivexpand2`), fragmentation/reassembly, compressed commands, reliable ACK/retransmission, Issue #36 voice rollover & legacy Opus normalization, and monotonic keepalive tests.
- **M3 (`ts3-session`)**: Snapshot store, channel tree flattening, single-command admission, bounded server-confirmed disconnect, liveness probe, moderation/control/text/poke commands, and loopback TCP file download/upload/image/avatar transfer tests.
- **M4 (`ts3-ffi`)** covers Swift binding generation, Swift 6 type checking and linking for both arm64 iOS targets, and a macOS runtime check for cancellation, callbacks and confirmed disconnect.

## Consequences

- Android 1.5.0 stays completely unaffected while the Rust core matures.
- SwiftUI and `AVAudioEngine` integration can use the Alpha bindings. Independent interoperability has been exercised on a disposable TS3 3.13.9 loopback instance. TS5 and TS6 remain unverified.
- When the Rust core has completed real-server soak testing on iOS/iPadOS, Android can optionally migrate behind `Ts3SessionClient` in a separate, reviewable ADR.

## Internal Alpha hardening and migration order

The 1,469-line session client mixes session lifetime, command ownership, snapshot
events and two file protocols. Start with loopback regressions. Keep the public
client as the entry point and move admission, event dispatch, lifecycle, controls,
file replies and replacement into private modules in that order. Keep the snapshot
store responsible for channel visits. Separate handshake processing from transport
I/O and reuse the transport's bounded queue at the FFI boundary. `ts3-session/src/models.rs`,
`ts3-ffi/src/types.rs`, and `ts3-ffi/src/client.rs` are split into domain submodules
(each under 300 lines) while preserving exact public Rust paths and UniFFI Swift
signatures; large async I/O chunk/datagram buffers are heap-allocated to protect
512 KiB Apple background stacks. Keep redaction with the sensitive types and extract
shared mock peer behavior before adding more scenarios.

Android remains on TS3j. The [Alpha validation record](../testing/RUST_PROTOCOL_ALPHA_2026-12-22_ZH.md)
distinguishes isolated server results from physical network and iOS hardware gates.
The transport keeps its existing handshake / I/O boundary. Keep the TS3j version
profile together and isolate loss injection and mock voice routing in test helpers.
Keep the modern login mock focused on wire ordering and put cross-client acceptance
in the session tests.

The wire transport tracks retransmissions in a separate module. Plaintext ACKs
cannot confirm delivery. An authenticated result with a matching `return_code`
and valid numeric `id` ends retries for a session command. Direct ACK waiters
still require transport ACKs. The Rust wire and session layers share
`ParsedCommand::terminal_result`, an additive helper requiring no caller changes.

The pending command owns a permit until its terminal reply or teardown.
Each request carries a session-local `return_code`. Reject mismatched tags and
require tagged terminal replies after the peer first echoes the correct code. User
cancellation only drops the waiter. The snapshot store checks a private UID or
channel visit under the same lock used to submit the command. Closing or replacing
a connection invalidates the in-progress generation before releasing the old socket.
Self-leave stops new work and has one owner for the disconnected status.

Swift callbacks are dispatched through a bounded queue outside the I/O workers,
coalescing snapshots to the newest view and protecting critical lifecycle transitions
from backpressure eviction. Closing the FFI client permanently releases its listener;
use `disconnectBounded` to reuse the client. The build connects UniFFI 0.33 future
cancellation to all throwing Swift methods (`CancellationError`) and all cancellable
nonthrowing query/control/probe methods (safe `Unknown`/`Unconfirmed` fallbacks),
while leaving `close` and `disconnectBounded` uninterruptible. Regenerate Swift and
the framework together when upgrading UniFFI.

Sessions derive per-identity `hwid` from the identity UID (matching Android), expose
structured `server_error_code` / `retry_after_seconds` / failure categories (including
`Banned`) without leaking freeform server text, interleave IPv6/IPv4 candidates with
Happy Eyeballs fallback (never retrying server refusals), scope cancelled directory
listing drains per `(channel, path)`, verify `expected_uid` on moderation/poke requests,
expose non-blocking transport telemetry, and support constant-memory streaming file
transfers with progress observers alongside async cancellable identity PoW helpers.

The [file replacement procedure](0046-channel-file-and-avatar-uploads.md) keeps
the file slot and original session through installation and rollback. A conflicting
writer can still win the race between checking a path and renaming it. Preserve
the backup and report `ReplacementUnconfirmed` if recovery cannot be confirmed.
A rejected upload alone never authorizes deletion of the requested path.
See the [Alpha migration notes](../../rust/README.md#integration-and-migration)
for caller changes and the limits of the synthetic modern login test.

## Issue #36 receive path

The packet, codec and transport modules each exceeded 300 lines. The voice body
types and legacy Opus rules now live together in `packet/voice.rs`, with the
original exports retained. The codec validates each datagram and advances the
outer counter once. The transport counts one received packet, then dispatches
each matching Opus segment using the first segment's sequence number plus its
offset. Session and Swift callback signatures stay unchanged. The shared mock
server's voice helper exercises this boundary through a Swift callback.

Keep the receive buffer policy in private `datagram.rs`, voice validation in
`codec/voice.rs` and event delivery in `transport/voice.rs`. This keeps the
handshake and main I/O loops focused on sequencing. Future voice formats should
extend the packet rules first, then reuse those rules for admission and dispatch.
The Swift smoke program keeps the expected voice sequences in a separate test
fixture so adding a case does not duplicate its callback loop.

The handshake, control packets, whispers and ordinary voice retain a 2,048-byte
limit. After login, a complete legacy Opus Voice bundle can occupy up to 5,122
bytes including the server header, voice fields, segment count, four 1,276-byte
segments and optional trailer. This is a derived implementation limit. Both
receive buffers reserve one additional byte so a truncated prefix cannot pass as
an exact fit. A rejected voice datagram never advances the accepted sequence.
Transport counters measure datagrams, including codecs later rejected by the
session. The [validation record](../testing/RUST_PROTOCOL_ALPHA_2026-12-22_ZH.md)
distinguishes synthetic boundary cases from observed SDK payloads.

## Weak-network recovery and playout

The UDP loop already exceeds 300 lines. Keep bounded, connection-local receive
history in `transport/receive_history.rs` and exercise it with a deterministic
clock. A PONG must match one of the last 32 outstanding probes. Retire the
matched probe and all earlier ones in send order, so late responses cannot
replace a newer RTT or keep a dead path alive.

After validation, count every valid voice or whisper datagram and suppress
recent copies before bundle expansion and watchdog updates. Retain up to 128
per-connection randomized 64-bit fingerprints of the full datagrams, expiring
two seconds after last observation. This bounds storage without retaining audio.
Fingerprint collisions can suppress a distinct packet. A packet outside the
window can pass again. This is a best-effort media optimization. Session marker
checks and packet authentication still apply independently.

Do not sort UDP callbacks or discard a packet solely because its ID is lower.
The Swift per-speaker buffer reorders by inner sequence and retires sequences
once played, concealed or closed by an end marker. Preserve that lower bound
through re-priming until an explicit reset or idle eviction. An end marker
arriving first gets the normal priming window. Use the last decoded duration
for concealment and require a matching duration for in-band recovery.
