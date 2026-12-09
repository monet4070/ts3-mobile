# ADR 0043: Settings Information Architecture and Unified Option Controls

Status: accepted for 1.4.0

## Context

Through 1.3.1, settings entries grew incrementally across releases, leaving four structural issues:
1. Unbalanced top-level groups: a single-item Notifications group that jumped directly into Android system settings, a mixed Personalization/Identity/Chat History group, and a 5-item Help and About drawer that buried Background Voice Check.
2. Fragmented voice pages: Input and Output Devices and Voice Playback duplicated the full `Audio devices in use` card while Voice Playback carried a single radio group.
3. Missing live state readouts on the overview list and inconsistent trailing navigation indicators between in-app destinations and external/system jumps.
4. Three incompatible radio-selection visual treatments across Devices, Playback, and Appearance/Floating PTT, plus dense multi-line engineering disclaimers inline with primary controls.

## Decision

- Reorganize Settings Overview into four user-centric domains:
  1. **Voice and audio**: Listening and audio devices (merged device routing + playback profile), Microphone settings, Floating PTT, and (in WP4) Sound cues and haptics.
  2. **Notifications, identity and data**: Notifications and alerts (in-app channel status hub for Connection, Private messages, and Pokes), Identity and backups, and Local data and chat history.
  3. **General and background**: Appearance, and Background voice check (promoted out of Help).
  4. **Help and support**: Feature help (grouped into Quick start, Voice and floating PTT, Chat/files/identity), Diagnostics, and About and updates (combining installed version, update check, and GitHub link).
- Standardize Settings Overview rows: subtitles show dynamic current-state summaries (never static marketing copy); trailing icons distinguish in-app navigation (`ChevronRight`) from system/external jumps (`ExternalLink`).
- Standardize option controls to two right-aligned patterns:
  - `SettingsFlatRadioRow` for compact single-line lists (audio devices) without nested white `ListItem` surfaces.
  - `SettingsOptionCard` (1.5 dp primary border when selected, `primaryContainer` fill, trailing `RadioButton`) for descriptive option cards (playback profile, sound cue mode).
- Replace duplicated full `Audio devices in use` panels on the merged Listening and audio devices page with a single collapsible `CompactAudioDevicesStrip` at the top.
- Support progressive disclosure (`infoTitle`/`infoBody`) via a header info button in `SettingsSection` so secondary engineering limits stay accessible without cluttering primary controls.

## Consequences

- Existing `AudioDeviceSettingsScreen`, `PlaybackSettingsScreen`, `BackgroundRuntimeScreen`, `NotificationsSettingsScreen`, and `AppearanceScreen` remain clean composable building blocks while `AppSettings` routes users through the streamlined task-first screens.
- `GuideRoute.PLAYBACK` targets **Listening and output** and `GuideRoute.NOTIFICATIONS` targets the combined **Background and notifications** health hub.
- Settings UI tests and feature guides are updated to reflect the streamlined hierarchy.

## Revision (Task-First Settings Usability Pass)

- **Settings Overview (`SettingsOverviewScreen.kt`)**:
  - Split out of `AppSettings.kt` to keep the router concise.
  - Adds a conditional top attention banner when battery optimization, notification channels, or floating overlay permission require action, plus semantic status badges (`Ready` / `Needs permission` / `Needs attention`) on affected rows.
  - Embeds the miniature theme-preview cards (`InlineAppearanceSection` reusing `ThemeSwatch`) directly inside Settings Overview for 1-tap theme switching (3-column cards at standard font scale, stacked `SettingsChoiceCard` rows at large font scales).
  - Embeds version info, **Check for updates**, and **Open GitHub repository** directly at the bottom of Settings Overview, eliminating the 2-row shell page.
  - Consolidates local chat history and saved per-user volume resets under **Local data**.
- **Voice & Microphone Workbench**:
  - Moves **Microphone input source** into **Microphone settings** alongside an **inline local microphone test** (`InlineMicrophoneTrial.kt`) wired into the live draggable volume-gate meter with real-time `MicrophoneTrial.reconfigure(settings)` updates (preserving all ADR-0037 safety guards: never auto-starts, never transmits, stops on `ON_STOP`/navigation/timeout). Adds quick **Reset 100%** gain button, plain-language RNNoise detail, default mic mode selector, and confirmed reset.
  - Reorders **Listening and output** to put output device selection first (with device icons and concise routing summaries), listening enhancements second, playback profile third, and the collapsible live device strip at the bottom.
- **Floating PTT, Sound Cues, Health, Identity, Help & Diagnostics**:
  - **Floating PTT**: pins the live preview above the scroll body, hoists missing overlay/notification permissions to the top, and explains why **Show floating PTT** is disabled while keeping auto-show independently configurable.
  - **Sound cues**: moves the guardrail banner into `ⓘ`, hides irrelevant style/event cards when off or haptic-only, adds inline style preview buttons, and uses compact 48 dp icon preview actions on event rows.
  - **Background and notifications**: combines background keep-alive and notification channels behind a single health conclusion card with semantic badges, folds low-level OS readouts, and avoids surfacing `NOT_CREATED` as an error state.
  - **Identity and backups**: surfaces the current UID with one-tap copy directly in the screen and validates backup passphrases live inside the dialog with visibility toggles.
  - **Feature help & Diagnostics**: adds keyword search and direct navigation to settings destinations in **Feature help**, and collapses the 12 raw connection counters by default in **Diagnostics**.
  - **Shared primitives**: fixes disabled text alpha in `SettingsToggleRow` / `SettingsOptionCard` / `SettingsFlatRadioRow` and widens `SettingsSection` `ⓘ` buttons to `48.dp`.
