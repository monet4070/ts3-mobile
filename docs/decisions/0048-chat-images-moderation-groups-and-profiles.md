# ADR 0048: Channel Chat Images, Optional Moderation, Group Icons, and Extra Identity Profiles

Status: accepted for 1.5.0

## Context

Users migrating from desktop TeamSpeak 3 and modern mobile clients frequently hit four high-frequency gaps:
1. Sending screenshots in channel chat and viewing same-server `ts3file://` image attachments inline without leaving the conversation.
2. Performing common host/moderator actions (moving a teammate, granting/revoking talk power to close the loop on talk-power requests, kicking, or creating a temporary channel) without bloating menus for regular members.
3. Identifying member server/channel groups via icons and reading the server's welcome message on connect.
4. Separating a high-security primary identity from alternate identities bound to specific server bookmarks.

## Decision

- **Channel chat images and bounded inline previews:**
  - `ChannelAttachmentFormatter` formats standard `[url=ts3file://...]filename[/url]` (falling back to bare `ts3file://` for bracketed IPv6 hosts) and validates round-trip parsing and UTF-8 bounds in `ts3-protocol`.
  - Direct image sending in `ChatComposer` is strictly restricted to **channel chat** (never private chat, preventing silent upload of private images into public channel file storage). Images are downsampled (max 2048 px), EXIF-oriented, re-encoded to JPEG without EXIF metadata under 4 MiB, uploaded to `/`, and linked automatically without clobbering the user's text draft.
  - Same-server `ts3file://` image attachments can auto-preview inline inside chat bubbles via a session-scoped, in-memory LRU (`ChatInlineImageScope`, max 16 MiB) using a single serial transfer mutex and a pre-transfer `maxBytes` check (`4 MiB` for auto-preview, `10 MiB` for manual preview) in `Ts3jChannelFileTcp.stage`. External HTTP(S) image URLs are never auto-fetched to prevent IP-grabber tracking. Users can choose Always / Wi-Fi only / Manual in Local data settings (`ts3_chat_image_preview.xml`, backup-excluded).
  - The cache survives tab changes and is released when the connected view or connection attempt ends. An evicted preview can be loaded by tapping its placeholder or by returning to the message with auto-preview enabled.
  - Queued automatic downloads recheck the preview policy immediately before transferring. The full preview stages the original once and hands those bytes to the verified save flow. Protected attachments in the current channel reuse its known password while the visit is valid.
  - The picker retains image preparation and upload across configuration changes. Upload and link submission use the same connection and channel visit. A confirmed link failure can retry the link without uploading the file again.
  - Opening the full preview cancels and waits for an in-flight thumbnail of that attachment. A verified original above the preview size limit remains available to save. The active send dialog stays visible when chat notification navigation changes the underlying page.
- **Optional lightweight moderation four-pack:**
  - `Ts3jModerationCommands` adds `clientmove`, `clientedit (client_is_talker)`, `clientkick (reasonid 4/5)`, and temporary `channelcreate` behind bounded FIFO command execution and `UNSUPPORTED` defaults on `Ts3SessionClient`.
  - Exposed through `SessionModerationActions` and gated behind an off-by-default setting (`ts3_moderation_preferences.xml`, backup-excluded) so regular member menus stay clean.
  - Member Details shows the talk-power result as soon as the server responds. Moving a client reports channel password, capacity, and missing-channel errors.
  - Pending confirmations expire when the connection attempt changes. Member commands check the selected UID and connection attempt again before sending.
  - Member details and drag gestures also expire when the connection attempt changes or the selected member leaves.
- **Member group icons, welcome message, and channel tree polish:**
  - `StateAwareTeamspeakClientSocket` captures `virtualserver_welcomemessage`, `notifyservergrouplist`, and `notifychannelgrouplist`; `GroupIconRef` separates built-in system IDs (`100..600`, rendered locally without file transfers) from custom server icons (`ServerImage.Icon`, loaded lazily through `ServerImagePreviewScope`).
  - `ChannelSpacer` parses root `[spacer]` / `[cspacer]` / `[rspacer]` / `[*spacer]` dividers; `ChannelParticipantRow` applies a subtle speaking-row highlight; `ServerWelcomeBanner` displays dismissible per-session welcome text with BBCode link confirmation and no persistence.
- **Extra identity profiles and bookmark binding:**
  - The primary identity vault (`ts3_identity`) remains completely unchanged for zero-risk upgrades.
  - Up to 9 additional named profiles live in a separately Keystore-encrypted, backup-excluded DataStore (`ts3_identity_profiles`, alias `ts3_mobile_identity_profiles_v1`), sharing `IdentityUseGate` to forbid mutations during active sessions.
  - `ServerBookmark` adds optional `identityProfileId: String?`. `BookmarkCodec` remains byte-compatible with `v1` when unbound and writes `v2` when any bookmark binds a profile; `decode` reads both `v1` and `v2`. Connecting with a missing bound profile fails closed instead of silently substituting the default identity.
  - Encrypted bookmark exports omit local bindings. Import preserves the binding of a matching local bookmark and creates new bookmarks with the default identity, including when reading an older payload with a profile ID.
  - Password-free imports preserve saved server credentials on the same endpoint and channel credentials for the same default channel. A changed endpoint does not inherit local secrets or identity bindings.
  - The encrypted connection form supports a v2 record for the selected extra identity. Existing v1 records remain readable, and an unbound form still writes v1.
  - The connection form shows the selected extra identity and can switch that form back to the default identity. A missing or unreadable bound identity stops the connection and reports a localized error. The profile repository serializes connection reads with mutations and uses read-only DataStore snapshots for queries.

## Consequences

- All four features preserve `ts3-protocol` as pure JVM, keep existing large files thin via dedicated collaborators, and explicitly exclude all new local stores from Android cloud backup and device transfer.
- Heavy TS6-only streams and public server directories remain out of scope.
