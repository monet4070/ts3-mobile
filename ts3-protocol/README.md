# ts3-protocol

JVM-only protocol adapter. It owns the TeamSpeak session behind
`Ts3SessionClient`, converts ts3j events into immutable `SessionSnapshot` values
and keeps every ts3j type inside this module. See
[`docs/decisions/0004-take-ownership-of-ts3j-dependency.md`](../docs/decisions/0004-take-ownership-of-ts3j-dependency.md)
for the pinned dependency policy and [`ARCHITECTURE.md`](../ARCHITECTURE.md) for
the module boundaries.

## Session interface compatibility

`EncodedVoiceSource.isTransmitting` defaults to the existing `isReady()` for
source compatibility. Capture implementations should override it with active
capture state. `TalkspurtMicrophone` uses that state for ts3j readiness and returns
an empty frame for a temporary queue gap: the pinned sender skips that tick
without ending the talkspurt. Capture stop emits the end marker on the next
sender tick; source failures report once. The offline regression invokes the
actual ts3j `MicrophoneTask` with a fake datagram seam. All modules are rebuilt
together; this does not promise ABI compatibility for external implementations.

`Ts3SessionClient` keeps three separate capabilities:

- `disconnect(reason)` — the original blocking exit. It invalidates the session
  immediately and calls the transport's own disconnect; it does not bound the
  call, so it must not run on a user-visible path.
- `close()` — local resource release only. It never performs a protocol exit.
- `disconnectBounded(timeoutMs, reason)` — the new bounded, server-confirmed
  exit. The default implementation returns
  `DisconnectOutcome.UNSUPPORTED` and performs no I/O, so every existing
  implementation and test double stays source-compatible; only
  `Ts3jSessionClient` overrides it.

`DEFAULT_DISCONNECT_REASON` is the single source of the default reason string
used by both `disconnect` and `disconnectBounded`.

`DisconnectOutcome` reports what was observed, never a guess:

| Outcome | Meaning |
| --- | --- |
| `SERVER_CONFIRMED` | This session's own leave notification arrived inside the budget. |
| `NO_ACTIVE_SESSION` | No established session existed; no command was sent and nothing was waited for. |
| `TIMED_OUT` | The budget elapsed before the server confirmed the leave. The session is still released locally. |
| `FAILED` | Sending the leave command failed before any confirmation could arrive. |
| `UNSUPPORTED` | This transport cannot leave a session gracefully. |

A UDP acknowledgement, a local `close()`, a watchdog transition to
`DISCONNECTED` and another client's leave notification never produce
`SERVER_CONFIRMED`.

`Ts3jSessionClient.disconnectBounded` captures and invalidates the current
session before anything else, so the old listener, generation and microphone stop
being used at once, and a replacement session started meanwhile is never touched.
It emits no status: the caller owns the user-visible state once the session is
gone. The transport port `Ts3jClientSocket.disconnectBounded` carries the same
default `UNSUPPORTED`, so transports without a graceful leave stay compatible.

### Budget accounting

`timeoutMs` covers sending, confirmation and local reclamation in one monotonic
budget. The runner reserves up to 250 ms (at most one quarter of a short budget)
for cleanup before the deadline; there is no extra grace period afterwards.
The facade subtracts time spent detaching the session and entering its IO context.
A cleanup that cannot reclaim its workers reports `FAILED`, not completion.
`onRequestSent` is an optional callback after the first exit datagram is written;
it does not establish server release, and ACKs do not establish it either.

## Fixed ts3j blocking points

Android uses [`com.github.monet4070:ts3j:ts3mobile-1-voice.3`](https://github.com/monet4070/ts3j/releases/tag/ts3mobile-1-voice.3)
from the bundled repository. TS3j keeps each UDP packet intact for the reader
and delivers recognized legacy Opus frames individually through `setVoiceHandler`.
The Kotlin adapter forwards each callback once. Dependency updates require
a new tag, source lock, verified artifacts and reviewed module locks (ADR-0004).
The findings below come from the cached jar (`javap -p -c` on
`LocalTeamspeakClientSocket`, `AbstractTeamspeakClientSocket`, `PacketResponse`,
`PacketBodyType`) and the matching upstream source.

- `LocalTeamspeakClientSocket.disconnect(String)` waits up to 10 s for
  `CONNECTED` when the state is `CONNECTING`/`RECONNECTING`, writes
  `clientdisconnect` with `reasonid=8` and `reasonmsg`, then waits up to 30 s for
  `DISCONNECTED`. Worst case 40 s, on the caller's thread, and it never proves the
  server released the session. This is why the bounded path does not call it.
- `AbstractTeamspeakClientSocket.writePacket(PacketBody)` builds the command and
  delegates to `writePacket(Packet)`. `COMMAND` is splittable, so the write takes
  `synchronized (sendLocks.get(PacketBodyType.COMMAND))` and then calls
  `writePacketIntl` per fragment.
- `writePacketIntl` encrypts through `getTransformation().encrypt`, registers a
  `PacketResponse` in `sendQueue` with `maxTries = 30` for resendable types
  (`COMMAND.canResend()` is true), calls `writeNetworkPacket` (the
  `DatagramSocket` send) and then loops
  `while (retries < maxTries && getState() != DISCONNECTED) { response.waitForAcknowledgement(1000L) }`.
  So one command write can block for about 30 s; it exits early once the state is
  `DISCONNECTED`; the 1 s acknowledgement wait is a `CompletableFuture.get` and is
  interruptible; an `InterruptedException` is wrapped into a `RuntimeException`.
- `LocalTeamspeakClientSocket.close()` is only `DatagramSocket.close()` plus
  `commandExecutionService.shutdown()`. It does not change the connection state,
  does not interrupt the reader/handler threads and does not join them.
- `setState(DISCONNECTED)` sets `reading = false`, which interrupts the
  `TS3J/NetworkReader` and `TS3J/NetworkHandler` threads, and calls `onDisconnect`,
  which takes the socket's `commandSendLock` to fail and clear awaiting commands.
- `NetworkReader.run` exits on `EOFException`/`InterruptedException`/`Throwable`
  and then moves the state to `DISCONNECTED` if it is not already there, so closing
  the `DatagramSocket` converges the state without any extra help.
- `setMicrophone(null)` calls `gracefulStop()` on the microphone timer and clears
  the field, so voice sending stops on that socket.
- The server commands reach `LocalTeamspeakClientSocket.process` through
  `LocalClientHandlerFull`/`LocalClientHandlerRetrievingData`, which is where this
  module observes `notifyclientleftview` with `clid == clientId` for the
  confirmation. `Command.build()` escapes parameter values with
  `Ts3String.escape`, so the reason text is escaped by the library and not here.

## How the bounded exit is implemented

The runner sends `clientdisconnect` through ts3j's encoding, encryption,
sequence and reliable ACK path. It observes a matching server self-leave while
sending is still in flight, so a lost ACK cannot hide a confirmed exit.
Every completion and interrupted wait releases the captured transport.

`SocketOperations` registers connection, subscription, channel/liveness calls
and writers before they enter the library's monitors. Closing this socket
interrupts its registered operations, including the writer holding COMMAND's
monitor; queued writers can then leave rather than waiting for a one-second
retry slice. Nested operations retain one ownership record. Registration and
interruption share a lock so a completed call cannot be interrupted after
returning to its next dispatcher task. Flags set by this socket's stop are
cleared when the outer operation exits; pre-existing caller interrupts survive.
The runner waits for registered work and its own workers inside the same deadline.

`StateAwareTeamspeakClientSocket` is extracted into its own file because the
adapter exceeded 300 lines when cancellation/progress handling was added.
`SocketOperations` owns cancellation; session/generation ownership remains in
the facade. The facade's existing listener/diagnostics decomposition remains
separate work in `ARCHITECTURE.md`. No dependency version or lockfile changes
are needed for this approach.

## Remaining evidence limits

The library's monitor is not itself interruptible; its owner is canceled through
the controlled adapter. This relies on the pinned library's interruptible ACK
wait and socket-close behavior, which the real-command-path fixtures exercise.
A future dependency upgrade must recheck those boundaries. Arbitrary external
code that ignores interruption is outside the transport contract.
A handshake with no established local session reports `NO_ACTIVE_SESSION`,
which does not prove that the server never admitted it. Server confirmation
requires a real matching self-leave notification. Physical-device callbacks,
server release and audio-stop timing remain separate acceptance work.

## Tests

- `BoundedDisconnectTest` — the runner's deadline, release ordering, thread
  reclamation and outcome mapping against a controllable target.
- `BoundedSocketDisconnectTest` — the production adapter and the real ts3j socket:
  the command that is written, the confirmations that are accepted, a lost
  acknowledgement, a blocked write and a queued sender, all without opening a
  socket or contacting a server.
- `StateAwareTeamspeakClientSocketTest` — the confirmation and session-state
  primitives.
- `Ts3jSessionClientTest` — session-level capture, release, listener and
  generation isolation, idempotence and the `UNSUPPORTED` default.

These are JVM fixtures. They do not prove that a real server releases the session,
that a phone stops sending audio, or that the task-removal callback runs at all.

## Failure classification compatibility

ConnectionStatus has a defaulted trailing ConnectionFailureCategory. Existing
Kotlin constructor calls remain source-compatible; consumers are rebuilt together,
without an ABI promise for precompiled clients. Category and retryability use the
same cycle-safe cause-chain decision. The first command failure takes precedence:
only the observed CommandProcessException clone-limit text qualifies. No guessed
server error code or generic text exception starts clone-limit recovery.

## Session command admission

In the 1.5.0 development build, each production socket keeps one ordinary
command in TS3j. A worker holding the fair submission lock waits for the
previous terminal server command (`error`, including success). The receive
thread signals availability only after TS3j finishes processing that reply.
TS3j can therefore finish the current command without writing a queued successor
and waiting for its ACK on the receive thread. Bounded disconnect still has its
own send path.

An unclaimed request expires locally. Each liveness attempt has up to 500 ms
for admission, including its worker slot. If blocked, it returns `NOT_SUBMITTED`
and the monitor may try once more within its five-second budget. This decision
uses the request's own claim state. A reused command number cannot carry
transmission evidence into a new probe. A claimed command can remain unconfirmed.
Until the terminal reply or socket replacement, subsequent commands time out
locally. No caller interruption is treated as proof of server cancellation.

Successful `clientmove` commands no longer fabricate a participant update.
Consumers must use the observed self location from `onSnapshotChanged`.

## Channel and private text

The additive `Ts3SessionListener.onTextMessage` callback has a no-op default.
`Ts3SessionClient.sendTextMessage(target, body, timeoutMs, canSubmit)` defaults to
`Unsupported` for adapters without text support. The optional submission predicate
must be quick and free of I/O. The pinned adapter checks it on the captured socket
before queue ownership; supported targets are Channel (mode 2) and Private (mode 1).
Private carries a numeric client ID and an optional expected UID. The facade
rechecks its current participant snapshot before submission and queue ownership;
the application additionally verifies attempt ownership and the conversation mapping.
The optional trailing UID preserves existing Kotlin constructor calls; all modules
are rebuilt together, without a precompiled-client ABI promise. Nicknames never select targets.

Accepted requires a successful command response. Rejected contains fixed categories
and an optional numeric code; NotSent requires an unclaimed request. Timeout,
interruption or transport failure after queue ownership yields Unknown. Caller
cancellation propagates. There is no retry, delivery/read receipt or queue migration.
Chat and poke admission is capped at two seconds within the five-second UI budget.
Channel text requires the current channel visit to match again at submission.
Already submitted commands can still complete after the caller stops waiting.
See [ADR 0049](../docs/decisions/0049-channel-voice-and-command-admission.md).

## Poke

`Ts3SessionClient.pokeClient(Private, reason, timeoutMs, canSubmit)` and
`Ts3SessionListener.onPoke(Ts3PokeEvent)` are additive ports with Unsupported/no-op
defaults. The adapter encodes `clientpoke clid=... msg=...`, allows an empty reason
and conservatively limits outgoing reasons to 100 UTF-8 bytes. Incoming reason
text is bounded at 16 KiB; missing fields remain explicit and model strings redact
identity/content. Poke and text share queue ownership, context checks, response
categories and the single bounded worker, including Unknown/no-retry semantics.
No upstream dependency changes are required. See ADR-0015 and the poke delivery record.

## Presence and channel details

The additive updatePresence and channelInfo ports return typed control outcomes
and default to Unsupported. The production adapter uses clientupdate (away/message,
input/output mute) and channelinfo cid=... through the same BoundedSessionCommands
runner as text/poke. Server success is acknowledged; timeout after ownership remains
Unknown, with no automatic replay of that submission. A new connection may apply
current desired presence, and callers may explicitly request retry.
Away text is limited to 256 UTF-8 bytes and escaped exactly once. Descriptions are
plain text bounded to 16 KiB. Missing/invalid optional channel and away fields stay
unknown or preserve prior values. Caller context and the captured socket generation
are rechecked before queue claim; stale response data is not published into a new
application session. Default channel configuration is application-side channel
restore, not a change to identity, password hashing or the handshake wire format.

## Read-only files in 1.3.0

Channel-file handles expire when their channel visit or session ends. Attachment
references must match the connected virtual server. The adapter reads an exact
byte limit from the active session peer; file offers do not choose a different
host. Android owns the save picker, temporary staging and image decoding. There
are no upload operations. See the [file guide](../docs/USER_GUIDE.md#files-and-server-images)
and [1.3.0 verification status](../docs/release/CANDIDATE_STATUS_2026-11-25.md).
