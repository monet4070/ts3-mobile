# ADR 0044: Persistent Per-Participant Volume and Mute Settings

Status: accepted for 1.4.0

## Context

Through 1.3.1, local per-participant playback volume (0–200%) and mute overrides lived exclusively in `TeamSpeakService` memory and were lost on disconnect/service restart. Users repeatedly had to re-adjust loud or muted teammates on every session.

## Decision

- Persist per-participant volume and mute overrides in an independent preferences DataStore (`ts3_participant_audio`) owned by `Ts3MobileApplication`, isolated from identity, bookmark, and chat-history stores and excluded from Android cloud backup and device transfer. A dedicated Android Keystore key protects the records with AES-GCM. Earlier development builds’ plaintext entries migrate on load.
- Persist only opaque stable TeamSpeak UIDs (`key.isNotBlank() && !key.startsWith("session:")`); transient session client keys remain in-memory only. Never store nicknames, server addresses, or channel identifiers.
- Remove entries that return to default (`volumePercent == 100 && !muted`) and enforce an LRU bound of 200 entries (`MAX_PERSISTED_PARTICIPANTS = 200`), evicting the least recently updated UID when full.
- Use `resetCorruptPreferences("participant_audio")` so damaged preference files reset cleanly without affecting identity or bookmark vaults.
- Default persistence to enabled with an explicit toggle and a confirmed **Reset all saved volumes** action in **Listening and audio devices** and **Local chat history**, which clears persisted records and immediately resets active service gains.

- Serialize preference writes and resets in submission order. Preserve unreadable encrypted entries until explicit reset. Restore stable overrides at each manual connection and discard transient session keys. A connection reads the latest durable entries plus pending edits in submission order. The pending overlay includes writes in progress, reset, and the persistence switch, so an immediate connection applies the same mute and gain values that will be saved.

## Consequences

- Returning to a server automatically restores previous per-user volume and mute choices for teammates with stable UIDs.
- Disabling persistence stops writing future edits without silently discarding active in-memory session adjustments until reset or disconnect.
