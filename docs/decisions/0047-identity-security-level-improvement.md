# ADR 0047: Offline Identity Security Level Improvement

Status: accepted (1.5.0 WP1).

## Context

TeamSpeak 3 servers can require a minimum identity security level (commonly 16–26) before allowing a client to connect. TS3 Mobile creates new identities at level 10 by default, and imported desktop identities may also have a lower level than a target server requires. The pinned `ts3j` library provides `Identity.improveSecurity(int)`, which runs a synchronous uninterruptible loop without progress callbacks or partial-save support.

## Decision

- Implement a pure-JVM, coroutine-cancellable SHA-1 proof-of-work stepper (`Ts3IdentitySecurityImprover`) in `ts3-protocol` that reuses `LocalIdentity` for key decoding, validation, and export without reimplementing elliptic-curve cryptography.
- Step `keyOffset` using preallocated buffers, checking coroutine cancellation and graceful-stop requests every 4,096 hashes and matching TeamSpeak 3's exact leading-zero-byte + first-non-zero-byte trailing-zero-bit level rule.
- Bound the target level to `1..32`, offering quick mobile-friendly presets (`16`, `20`, `23`, `26`) and requiring an explicit confirmation dialog above level `26`.
- Run computation under a single `IdentityUseGate` maintenance lease (`IdentityRepository.improveSecurityWithMaintenance`) so connections, backups, and restores cannot race with security-level upgrades; cancelling or closing the screen immediately releases the lease.
- Commit upgraded offsets in place via `IdentityStore.updateSameIdentity`, verifying identical UID and strictly higher security level while preserving any existing rollback identity from a prior identity replacement.
- Allow users to stop early and save any higher intermediate level already discovered (`PARTIAL_SAVED`), or cancel and discard without mutating storage.

## Consequences

- Users can meet high server security-level requirements offline directly on Android without changing their TeamSpeak UID or server group permissions.
- Existing rollback points remain intact and are not overwritten with a lower-offset copy of the same UID.
- High targets (>26) remain CPU-intensive on mobile hardware; the UI warns users and always allows stopping early to keep intermediate progress.
