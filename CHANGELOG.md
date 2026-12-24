# Changelog

**1.0.0**, released on **2026-11-04**, is the first stable release. Earlier versions
used milestone naming. After 1.0.0, patch versions are intended for compatible fixes
and minor versions for compatible features; Android versionCode increases for
each distributed update.

## 1.6.0 (versionCode 21)

[English Release Notes](docs/release/1.6.0/RELEASE_NOTES.md) · [中文更新说明](docs/release/1.6.0/RELEASE_NOTES_ZH.md) ·
[Publishing & Attestation](docs/release/PUBLISHING.md) ·
[Legacy Opus Analysis (ZH)](docs/testing/ISSUE_36_LEGACY_OPUS_ZH.md)

### Added

- **Dedicated Car Mode (C+) ([#40](https://github.com/monet4070/ts3-mobile/pull/40)):** Adds an immersive in-car voice screen with a large high-contrast PTT pad (explicit **Tap to toggle** / **Hold to talk** selector, turning red only once the service confirms transmission), active and last speaker telemetry, quick channel switching with a landscape-friendly password dialog, 48:52 landscape dual-column layout with left/right swap, compact-screen visibility for channel info + talk pad, multi-touch and primary-finger-lift guards, and service-binding readiness across rotation and recreation.
- **In-session playback recovery & network-handoff controls:** After a safety mute, choose an output and confirm playback directly from Channels, Users, Chat, or Car Mode (with a speaker warning on **System automatic**; resuming playback never starts the microphone). During network changes, inspect live connection, playback, and microphone status from the voice bar, and flag channel changes after reconnect before speaking.
- **Attested GitHub Actions release pipeline & manual cloud APK workflow ([#41](https://github.com/monet4070/ts3-mobile/pull/41)):** Adds a protected-tag `Release APK (Attested Draft)` workflow with SLSA build provenance attestation (`actions/attest-build-provenance`), encrypted R8 mapping archival, audited `tools/package_release.py` packaging, a `Build APK (Manual)` workflow, and the bilingual [Publishing Guide](docs/release/PUBLISHING.md).

### Fixed

- **Legacy client Opus voice compatibility & bundle unpacking ([#36](https://github.com/monet4070/ts3-mobile/issues/36)):** Pins `ts3j` `ts3mobile-1-voice.3` (rebuilt and hash-verified via `tools/ts3j-source.lock.json`) to handle `0x10`/`0x40` legacy voice/whisper packets and unpack legacy `0x10` equal-width Opus Voice bundles (`N = 2..4`, first-segment sequence anchoring) with atomic fallback to single-frame prefix correction. Isolates single `VOICE`/`VOICE_WHISPER` read errors without tearing down the session, excludes legal empty end-of-stream markers from error counters, recovers single corrupt Opus frames, and surfaces privacy-safe voice reception diagnostics in **Settings → Diagnostics**. Reporter confirmed quiet PTT starts with QA-v4.1; `voice.3` bundle field verification on legacy clients remains tracked.
- **Bluetooth output checks & playback resume safety ([#39](https://github.com/monet4070/ts3-mobile/pull/39)):** Verifies the rendered session snapshot and active route under lock before lifting safety mute, checks exact Bluetooth port IDs for manually selected outputs, re-verifies protected output routes before every write so stale confirmations after disconnect/reconnect cannot leak audio, keeps notifications/Quick Settings/floating PTT unable to bypass safety mute, and publishes chat image preview state on the main Compose snapshot.

### 中文摘要（1.6.0 对比 1.5.0）

- **独立车载模式（C+）**：新增高对比度车载对讲页面，支持「点按开关 / 按住说话」显式切换（服务确认开始发言后对讲键才变红）、横屏 48:52 双栏与左右换边、小屏同时展示频道信息与对讲键、发言人遥测、横屏加密频道密码弹窗适配、多指误触与主指抬手防呆，以及旋转/重建等待服务绑定完成后再渲染。
- **蓝牙防外放加固、会话内恢复收听与切网提示**：恢复收听前在路由锁内校验会话快照与实时输出路由，手动选择蓝牙核对精确端口 ID，每次写入受保护输出前复核路由防止旧确认误解除静音漏音；触发安全静音后可直接从频道、用户、聊天或车载页选设备并确认恢复收听（选「系统自动」时提示可能外放，且绝不开麦）；切网时可在语音栏查看连接/收听/麦克风状态，重连后频道变化会在发言前提示。
- **旧客户端语音包兼容与 Opus 合包拆解（#36，`ts3mobile-1-voice.3`）**：支持 `0x10`/`0x40` 语音与私语包及 `0x10` 等长 Opus 合包拆解（`N = 2..4` 与首段编号对齐，未命中整包回退单帧前缀修正），单包读错隔离不断线，合法空尾包不计错误，单帧损坏局部恢复，并在 **设置 → 诊断** 展示收音告警与计数。
- **受保护云端签名发布与构建溯源**：新增绑定受保护标签的 GitHub Actions Draft Release 发布流、构建溯源证明（Artifact Attestation）、加密 R8 mapping 留档与维护者发布手册；修复聊天图片预览主线程快照发布时序。

## 1.5.0 (versionCode 20)

[English Release Notes](docs/release/1.5.0/RELEASE_NOTES.md) · [中文更新说明](docs/release/1.5.0/RELEASE_NOTES_ZH.md) ·
[Two-Endpoint Verification / 真机双端验收](docs/testing/PHYSICAL_TWO_ENDPOINT_ACCEPTANCE_1.5.0_2026-12-12_ZH.md) ·
[Roadmap after 1.5.0 (ZH)](docs/plans/ROADMAP_AFTER_1_5_ZH.md)

### Added

- **Channel chat image sending & bounded same-server inline image previews ([ADR-0048](docs/decisions/0048-chat-images-moderation-groups-and-profiles.md)):** Send images directly in channel chat (EXIF stripped, compressed under 4 MiB, uploaded to current channel files, and linked via desktop-compatible `ts3file://` without clobbering typed drafts; strictly disabled in private chat). Same-server `ts3file://` image attachments auto-preview in-memory up to 4 MiB (default **Wi-Fi only**, configurable Always / Wi-Fi only / Manual in **Settings → Channels and chat**; external links are never auto-fetched) and open full-size preview with verified save on tap.
- **Optional admin quick actions ([ADR-0048](docs/decisions/0048-chat-images-moderation-groups-and-profiles.md)):** Off-by-default toggle in **Settings → Channels and chat** adds long-press drag-to-move in the channel tree (with floating target indicator and edge auto-scroll), Move to channel… picker and Grant/Revoke talk power inside Member info, Kick from channel/server (confirmed, optional reason) in the member menu, and Create temporary channel in the session menu, with explicit permission and conflict feedback.
- **Member info, group icons, server welcome banner & channel tree polish ([ADR-0048](docs/decisions/0048-chat-images-moderation-groups-and-profiles.md)):** Displays original desktop-style silhouette+letter built-in badges and custom server/channel group icons in strictly column-aligned channel rows, opens a rich Member info dialog on long-press (avatar, region flag, version/platform, online time, server & channel groups, local listening volume & mute, and admin talk-power/move controls when enabled while preserving tap-avatar volume controls), adds a collapsible dismissible server welcome banner with safe BBCode links, renders root TeamSpeak spacer channels as dividers, and highlights active talkers in the channel tree.
- **Extra identity profiles & bookmark identity binding ([ADR-0048](docs/decisions/0048-chat-images-moderation-groups-and-profiles.md)):** Create, rename, and delete up to 9 extra named local identities in a separately Keystore-encrypted vault (`ts3_identity_profiles`) and bind any server bookmark to a chosen identity (`BookmarkCodec` v1/v2 backward-compatible; fails closed if a bound profile was removed).
- **Refreshed Stage UI, customizable appearance & settings search:** Introduces a warm-paper and terracotta palette with serif headings, 4 built-in panoramic channel-header illustrations plus solid charcoal and metadata-free local custom photo cropping (stored in `noBackupFilesDir`, excluded from cloud backup), 3 default avatar styles (Warm initials with Unicode grapheme support, Monochrome initials, Classic silhouette), a Reduce motion toggle, unified bottom sheets with a persistent stop-microphone bar for active continuous/gated capture, an adaptive floating voice capsule that reflows cleanly at large font scales and separates *Getting ready* from confirmed *Transmitting* states, a direct *Full microphone settings* shortcut in the mode sheet, and searchable direct-jump navigation in Settings.
- **Session responsiveness, channel voice confirmation & TS3j adapter hardening ([ADR-0049](docs/decisions/0049-channel-voice-and-command-admission.md)):** Moves optional `servergrouplist` / `channelgrouplist` queries out of initial connect so incoming voice arrives immediately after channel subscription; enforces a single-depth command turn (`SessionCommandTurn`) so queued commands cannot stall incoming voice callbacks or fire after context expiry and unblock immediately on disconnect; coalesces burst snapshot refreshes and moves notification updates outside the session lock; prioritizes explicit file uploads/previews over background auto-thumbnails and cancels off-screen auto-preview work; pauses continuous/gated capture until the target channel is confirmed (with explicit resume in the actual channel); distinguishes locally queued (`NOT_SUBMITTED`) from unconfirmed network-handoff liveness probes; and ships reproducible `ts3j` fork performance patches (`0002–0007`, including on-demand voice sender wake) for isolated QA verification while keeping the default build pinned to `ts3mobile-1`.
- **One-time 1.5.0 community maintenance notice & feedback shortcuts:** Shows a single, local-only, fail-closed notice on the first idle launcher entry to 1.5.0 explaining that regular updates will slow down after 1.5.0 and inviting users to submit GitHub Issues and Pull Requests (never interrupts invite/notification entries or active sessions; permanently dismissed on any action and excluded from Android backup rules), plus direct **Report an issue or idea** links in **Settings → About and updates** and Settings search.

### 中文摘要（1.5.0 未发布新增）

- **频道聊天直发图与同服图片自动内联预览**：频道聊天支持直接选图发送（自动旋转矫正、去 EXIF 压缩至 4 MiB 内上传当前频道并发送桌面端兼容的 `ts3file://` 链接，不覆盖输入草稿；私聊严禁经由公共频道文件区发图）；同服图片附件支持 4 MiB 内纯内存自动缩略图预览（默认**仅 Wi-Fi**，可在「设置 → 频道与聊天」切换始终／仅 Wi-Fi／仅手动，绝不自动拉取外部网页图片防 IP 泄露），点按直接大图预览与校验保存。
- **可选管理员快捷操作**：在「设置 → 频道与聊天」提供默认关闭的开关，开启后支持频道树长按拖动成员换频道（悬浮目标胶囊＋边缘自动滚动）、成员信息页内「移动到频道…」选择器与授予／撤销发言权、成员菜单内踢出频道／服务器（二次确认＋可选原因）以及新建临时频道，清晰提示权限与冲突结果。
- **成员信息卡片、桌面风格组图标、服务器欢迎信息与频道树优化**：成员行纵列对齐展示原创桌面端风格小人＋字母内置图标与服务端自定义图标；保留顶部头像单点调音量，频道树长按成员呼出含头像、地区国旗、客户端版本／平台、在线时长、服务器组／频道组、本地收听音量调节及（开启时）管理员操作的成员信息弹窗；新增可折叠关闭的进服欢迎信息卡片、美化渲染经典 TS 分隔频道，并在频道树中对正在发言成员增加柔和底纹高亮。
- **备用身份档案与书签绑定身份**：保持原有默认主身份存储零改动，新增独立 Keystore 加密的最多 9 个备用身份档案，支持在服务器收藏中为指定服务器单独绑定身份（书签编码兼容 v1/v2，绑定的备用身份缺失时 fail-closed 拒绝静默回退主身份）。
- **全新暖纸舞台 UI、自定义频道外观与设置搜索**：升级暖纸×陶土橙配色与衬线标题层次，新增 4 款右侧构图内置插画、纯色背景及去 EXIF 仅本地保存裁切副本的相册自定义取景（存放在 `noBackupFilesDir` 排除云备份），提供暖色首字（支持 Unicode 字素与联合 Emoji）、单色首字与经典人像三款默认头像以及「减少动态效果」开关；重构悬浮语音胶囊以支持大字号自动双行重排、区分「准备发言」与真实「正在发送」状态，并在发话模式面板提供「完整麦克风设置」直达；设置页与底部面板统一增加常开/门控全局一键关麦条，并支持搜索直达定位常用设置项。
- **会话响应提速、频道发言保护与 TS3j 协议层加固（[ADR-0049](docs/decisions/0049-channel-voice-and-command-admission.md)）**：进房订阅完成后即交付已连接状态并异步补齐组资料，避免查组窗口丢失首句语音；引入单深命令提交控制（`SessionCommandTurn`）防止后续命令 ACK 拖慢收音或过期后迟发，并在断开连接时立即唤醒等待线程；大服突发事件合并快照刷新并将通知更新移出语音热路径锁；手动发图/看大图优先预约文件传输槽且自动取消已滑离屏幕的排队预览；进房/移频在服务端确认目标频道前暂不开麦并在移往别处时要求明确恢复；切网探活细分本地排队未发出与发包未确认；同时提供可复现的 `ts3j` 性能候选补丁（`0002–0007`，含按需语音发送唤醒）供独立 QA 包验证，默认发布依赖保持锁定 `ts3mobile-1`。
- **1.5.0 社区共建一次性提示与问题反馈入口**：在用户首次以桌面图标进入 1.5.0 且处于主页空闲状态时展示一次纯本地、零埋点且 fail-closed 的提示弹窗，说明 1.5.0 后将放缓常规更新节奏并欢迎提交 GitHub Issue 与 PR（不打断邀请/通知直达或活跃通话，点击任一按钮或关闭后永久不再弹出，偏好文件纳入 Android 备份排除规则），同时在 **设置 → 关于与更新** 及设置搜索中常驻「提交问题或建议 (Issues)」入口。

### Fixed

- Quick reconnect preserves a selected extra identity, and importing a password-free bookmark backup preserves locally saved credentials for matching targets.
- Background and lock-screen idle sessions no longer broadcast 1 Hz diagnostics updates through `TeamSpeakServiceState` or run 5-second audio diagnostic polling without active playback, reducing background coroutine wakeups and idle CPU usage.
- Moderation confirmations expire on reconnect. Channel image uploads survive rotation, wait for the server's chat result, and can resend a failed link without uploading again.
- Auto-preview honors the current network when each transfer starts. Saving an open chat attachment reuses the verified preview download.

- Quick Settings returns to the disconnected state when a session ends. The tile and active voice notification refresh when the app language changes, and new floating PTT windows use the selected language on Android 8–12L.
- Encrypted bookmark backups restore the selected tab and password-inclusion choice after configuration changes, open on Import for an empty bookmark list, and validate passphrases before submission.
- Channel file management shows operation-specific errors and keeps the file dialog open until a change finishes. Image previews respect EXIF orientation and remove their temporary downloads even when cancelled.
- Leaving an offline identity security upgrade asks whether to continue, discard progress, or save an improved level before exiting.
- The session menu offers Talk power in moderated channels and while a request is pending.
- Android backup and device-transfer rules explicitly exclude the app language, startup appearance, and first-connection permission preferences.

## 1.4.0 (versionCode 19)

[English Release Notes](docs/release/1.4.0/RELEASE_NOTES.md) · [中文更新说明](docs/release/1.4.0/RELEASE_NOTES_ZH.md) ·
[Verification Status & Release Gates / 验收状态](docs/release/CANDIDATE_STATUS_2026-12-10.md)

### Added & Changed

- **Channel file and avatar uploads:** Upload channel files up to 20 MiB with progress and overwrite confirmation. Replacement verifies a staged upload before moving the original, and file and avatar selection can continue across screen rotation. Open **My avatar** to preview a cropped image, upload it, or clear the current avatar.
- **Reorganized Settings information architecture & task-first usability ([ADR-0043](docs/decisions/0043-settings-information-architecture.md)):** Streamlined Settings Overview with a conditional permission/keep-alive attention banner, status badges, inline miniature-preview theme cards (responsive to large text), consolidated **Local data**, and an inline **About and updates** card. Upgraded **Microphone settings** into an all-in-one workbench with live inline local mic testing (real-time gate/gain/RNNoise adjustment without a modal dialog), mic mode selector, input device selection, 100% gain reset, and confirmed defaults reset. Reordered **Listening and output** to put output devices with icons first; pinned the **Floating PTT** live preview with hoisted missing-permission prompts; collapsed irrelevant **Sound cues** sections with inline style preview; unified **Background and notifications** behind a health conclusion card; surfaced copyable identity UIDs and live backup-passphrase validation; added searchable direct-jump **Feature help** and collapsible connection counters in **Diagnostics**.
- **Persistent per-user volume and mute ([ADR-0044](docs/decisions/0044-persistent-participant-audio.md)):** Persists local per-participant volume (0–200%) and mute overrides by opaque stable TeamSpeak UID (up to 200 LRU entries, encrypted using a dedicated Keystore key and excluded from backup and transfer), with an enable toggle and confirmed **Reset saved volumes** action in **Listening and audio devices**.
- **Priority speaker ducking:** Maps TeamSpeak `client_is_priority_speaker` in `ts3-protocol` and smoothly attenuates non-priority speakers by ~10 dB in `ParticipantGainMixer` while a priority speaker is actively talking (default on, toggleable in **Listening and audio devices**).
- **Classic English voice cues, earcons, and haptics ([ADR-0045](docs/decisions/0045-earcons-and-haptic-feedback.md)):** Adds **Settings → Voice and audio → Sound cues and haptics** with three feedback modes (**Sound + haptics**, **Haptics only**, **Off**), selectable sound packs (**Classic English voice** using built-in Apache-2.0 Ogg/Opus female announcements + crisp PTT mic clicks, or **Compact short tones**), media-stream playback without audio focus, per-event toggles (PTT, safety mute, connect/reconnect, channel switches & members, pokes) with in-page preview, and a strict privacy gate that suppresses speaker audio whenever playback mute, Bluetooth safety mute, or an unconfirmed Bluetooth route is active.
- **Floating PTT ergonomics:** Adds optional edge snapping with independent portrait/landscape position memory, idle opacity slider (35%–100%), an expanded one-tap listening mute/unmute button (disabled while Bluetooth safety mute requires route verification), and a unified permissions section.
- **Tasteful GitHub Star support prompt:** After at least 3 clean voice sessions (10+ minutes total or 5 clean sessions), offers a local-only, fail-closed post-disconnect prompt (capped at 2 reminders total with 14-day snooze and permanent opt-out, zero analytics) plus a quiet Star callout on **Check for updates**.
- **In-app verified updates & localized release notes ([ADR-0036](docs/decisions/0036-manual-update-checks.md)):** **Check for updates** now downloads compatible official GitHub Release APKs directly inside the app with live progress and cancellation, verifies the `BUILDINFO.json` SHA-256 digest plus package ID, `versionCode`, and signing certificate match, requests Android's unknown-sources permission on demand, and invokes Android's system `PackageInstaller` for confirmation (keeping browser download and release details as fallbacks). Release notes parse bilingual GitHub Release bodies (`<!-- lang:en -->` / `<!-- lang:zh -->` markers or bilingual section headings, with a 16,000-character body limit) so preview and full-note views default to the device language, with an `English` / `简体中文` switcher in the reader when both languages are present.

### 中文摘要（1.4.0 对比 1.3.1）

- **频道文件上传与个人头像**：支持上传 20 MiB 以内的频道文件，显示进度并在覆盖前确认。覆盖时先校验暂存上传，再切换原件，文件和头像选择可跨屏幕旋转恢复。可从更多菜单进入「我的头像」，预览裁剪效果、上传或移除头像。
- **设置信息架构与易用性重构**：总览页新增按需权限/保活预警条与状态徽章、内置原版微缩预览主题卡片一步切换（支持大字号自适应）、统一归口「本地数据」并将版本与检查更新合并收纳。将「麦克风设置」升级为含页内实时本机试麦、发话模式、麦克风输入源、100% 快捷还原与确认重置的一页式工作台；「收听与输出」置顶带图标输出设备；「浮窗 PTT」预览区吸顶固定且缺权限置顶提示；「提示音与触觉」按模式折叠无关区块并支持风格就地试听；合并「后台保活与通知提醒」健康结论卡；「身份与备份」直出可复制 UID 并支持弹窗内实时密码校验；「功能帮助」新增搜索与直达跳转，「诊断」默认折叠 12 项底层计数。
- **单人音量与静音持久化**：按稳定 UID 有界 LRU（上限 200 人）跨会话记住单人音量与静音，支持总开关与二次确认重置。
- **优先发言人自动闪避**：协议层解析 `client_is_priority_speaker`，混音层平滑压低非优先发言人约 10 dB 并在结束后平滑恢复。
- **经典英文语音提示与触觉反馈**：新增「提示音与触觉」页，默认内置桌面端 TS3 风格英文女声离线播报（连接/断线、切换频道、成员进出、被戳一戳）与清脆 PTT 对讲点击音，并可切换极简合成短音；复用媒体通路不抢焦点、支持页内试听，蓝牙防外放安全静音或路由未确认时严禁外放声音、仅触发触觉。
- **悬浮 PTT 手感增强**：新增贴边吸附开关、横竖屏独立位置记忆、空闲半透明度滑块（35%–100%）与展开态一键收听静音按钮。
- **克制的开源 Star 引导**：完全纯本地计数、零埋点且读取失败自动静默——仅在用户稳定完成多次正常语音会话（≥3 次且累计 ≥10 分钟，或满 5 次正常会话）并手动断开回到空闲页时最多轻提醒 2 次（支持 14 天后稍后再说与永久不再提示），并在「检查更新」页底部附带轻量 Star 支持卡片。
- **应用内下载校验安装与双语更新说明（[ADR-0036](docs/decisions/0036-manual-update-checks.md)）**：兼容的官方版本现可在「检查更新」页直接从 GitHub Releases 下载并实时显示进度与取消，下载完成后自动核对 `BUILDINFO.json` SHA-256 摘要、包名、`versionCode` 与签名证书一致，按需引导授予安装未知应用权限后直接调起系统 `PackageInstaller` 确认安装（并保留浏览器下载与版本详情页兜底）。同时将发布说明上限放宽至 16,000 字符，自动识别 `<!-- lang:en -->` / `<!-- lang:zh -->` 标记及历史双语标题，摘要与全文默认仅展示设备对应语言；存在双语时全文阅读页提供 `English` / `简体中文` 快速切换。

## 1.3.1 (versionCode 18)

[English Release Notes](docs/release/1.3.1/RELEASE_NOTES.md) · [中文更新说明](docs/release/1.3.1/RELEASE_NOTES_ZH.md) ·
[Verification Status & Release Gates / 验收状态](docs/release/CANDIDATE_STATUS_2026-12-06.md)

### Changed

- **Standard Bluetooth playback by default:** When Bluetooth output is expected, release builds now default to Android's standard `AudioTrack` performance mode (`PERFORMANCE_MODE_NONE`), 160–240 ms requested buffer capacity, a 40 ms startup threshold target, and an 8-second Bluetooth media keep-alive cushion between utterances. Wired/speaker low-latency output and the 240 ms per-speaker receive budget remain unchanged; dynamic speech playout, fixed 130 ms, and `VOICE_RECOGNITION` experiments remain disabled in standard release builds.
- **Speech-scoped background CPU and Wi-Fi locks:** Renews a timed CPU wake lock during active incoming speech and acquires an Android 10+ low-latency Wi-Fi lock while on Wi-Fi during active speech, releasing both on Bluetooth keep-alive or silence with bounded retry for transient Wi-Fi lock release failures.
- **Floating PTT permission diagnostics and lifecycle telemetry:** **Settings → Floating PTT → Permissions** checks app notifications and the **TeamSpeak connection** channel separately with a direct **Open notification settings** action; offline diagnostics add closed numeric `FLOATING_PTT_EVENT` reason codes and explicit empty states when no failure or audio save exists.
- **Password field hygiene:** Channel password dialogs hold input strictly in composition memory; connection, bookmark, invite, and channel password fields disable autocorrect consistently.

### Fixed

- **Floating PTT disappearing during long idle listening:** Separated overlay display intent (`FloatingPttLifecycle`), foreground microphone eligibility (`ConnectedPttPreparation`), and bounded capture (`FloatingPttPresses`). Idle listening in the same session and channel no longer dismisses the overlay after 5 minutes or when the launching background Activity is destroyed. Retained the 60-second press and 5-minute continuous/gate caps while leaving the overlay visible on timeout; added screen-lock pause and unlock restore (degrading to listen-only after 10 minutes locked or after revocation/reconnect), single bounded reattach on unexpected detachment, and explicit **Listen only · Tap to restore talk** / **Reconnecting** states backed by the visible private entry.
- **Bluetooth slow-start drain-thrashing:** Refreshed `PlaybackSession`'s monotonic clock after blocking `AudioTrack.start()` calls and granted a 500 ms first-speech recovery window when `submittedFrames == 0` so a startup budget reset on slow Bluetooth A2DP starts does not retire and recreate outputs in a loop.
- **Wi-Fi → mobile data handoff drops:** Extended default-network drop grace from 2 seconds to 8 seconds and updated `StateAwareTeamspeakClientSocket` to absorb transient datagram routing errors (`ENETUNREACH`, `EHOSTUNREACH`, `EPERM`, `ENETDOWN`, etc.) while connected without aborting ts3j reader/microphone loops, while preserving immediate failures for handshake, closed sockets, and non-transient errors.
- **Bluetooth safety mute, receive queue, and SCO routing:** Extended `ACTION_AUDIO_BECOMING_NOISY` safety muting to warm Bluetooth keep-alive tracks and Bluetooth detected under the system route; adjusted receive input-queue residence to 120 ms (150 ms for Bluetooth) so individual packet expiry releases only that packet's lease; parked idle playback workers with audio thread priority; serialized SCO call-route ownership, validated live SCO input on every positive read, and deferred Android call-route release until track retirement finishes.
- **Session concurrency, notifications, and corrupt storage recovery:** Dedicated a separate worker slot for read-only liveness probes; cancelled in-flight channel moves/restores on transport loss, exit, or replacement; surfaced an explicit retry prompt when Android declines a foreground connection start; hardened private-message and rejected-start notification cleanup; serialized capture snapshot delivery outside the lifecycle monitor and kept the microphone foreground type until capture teardown finishes; added confirmed **Clear local data** recovery (re-validating ciphertext inside the clear transaction) for permanently unreadable bookmark or offline-channel archives while auto-resetting damaged non-keyed DataStore preferences.

### 中文摘要（1.3.1 对比 1.3.0）

- **浮窗 PTT 稳定常驻与安全降级**：拆分浮窗显示意图、麦克风前台资格与有界采集租约，长时间空闲收听或后台启动页被回收后浮窗不再自动消失；保留 60 秒按住／5 分钟常开与门控采集硬上限，锁屏自动暂停并在解锁后恢复（锁屏超 10 分钟、系统撤权或真重连降级为 **仅收听 · 点按恢复发话**／**重连中**）；设置页新增应用通知与 **TeamSpeak 连接** 通知类别自检及跳转。
- **蓝牙默认标准音轨与慢起播修复**：蓝牙输出默认采用 Android 标准音轨（`PERFORMANCE_MODE_NONE`）、160–240 ms 缓冲、40 ms 起播目标与 8 秒句间静音垫保活，修复蓝牙 A2DP 慢起播触发预算重置后的连续循环退役，同时加固无回调／保活音轨防外放静音、输入队列单包过期与 SCO 通话路由切换（弱网动态时间拉伸、固定 130 ms 与 `VOICE_RECOGNITION` 实验保持关闭）。
- **Wi-Fi ↔ 移动数据切网保活增强**：默认网络中断宽限延长至 8 秒，已连接状态下容忍 `ENETUNREACH`／`EPERM` 等瞬时 UDP 路由错误而不打断保活与发麦循环，提高 Break-Before-Make 切网保活成功率。
- **后台电源、并发与本地存储恢复**：播放期间按需持定时 CPU 锁与 Android 10+ 低延迟 Wi-Fi 锁并在静默／保活时释放；加固只读探活并发、拒连提示、私信通知与停麦清理；损坏的加密收藏／离线频道保留原档并提供二次确认 **清空本地数据**，密码字段统一禁用自动纠错。

## 1.3.0 (versionCode 17)

[English Release Notes](docs/release/1.3.0/RELEASE_NOTES.md) · [中文更新说明](docs/release/1.3.0/RELEASE_NOTES_ZH.md) ·
[Verification Status & Release Gates / 验收状态](docs/release/CANDIDATE_STATUS_2026-11-25.md)

### Added

- **Connected floating PTT:** Included in standard builds with **Standard** and **Minimal** overlay styles, a compact fixed-height expanded speaker strip (up to three active speakers plus `+N`), silent notification recall, and optional **Auto-show when leaving the app** (Home or Back on the main screen on Android 12+, off by default, never starts recording). Hold mode transmits while pressed; other modes display live microphone state. The local-only recorder lab remains Debug-only.
- **Read-only channel files, chat attachments, and server images:** Browse channel files and explicitly download files or supported same-server chat attachments (20 MiB per-file limit, length-verified before saving via Android's file picker). Tap an available avatar in the Users list or a displayed custom channel icon to preview it; channel member rows keep their voice indicators. No uploads, automatic downloads, or cross-server retrieval.
- **Opt-in local chat history and BBCode formatting:** Off-by-default bounded encrypted archive (newest 7 days, max 500 messages / 512 KiB encoded total) for eligible new text messages, browsable and deletable offline per identity. Chat renders basic TeamSpeak BBCode, confirms external link destinations before opening, and preserves raw text on copy.
- **Bookmark credential isolation and offline channel lists:** Editing a bookmark's host or port clears saved passwords and the old default channel from the draft; editing only the default channel clears only its password. Unchanged bookmarks and the independent connection form are not modified. Added optional offline channel list saving (up to 100 channels per endpoint, max 6 endpoints) under bookmark More settings.
- **On-demand feature help:** Added **Settings → Help and about → Feature help** with offline guides and in-app control highlights; no tutorial opens automatically on launch.
- **Separate input/output audio devices and Bluetooth headset microphone options:** Added **Settings → Input and output devices** to choose physical microphones (with built-in position labels and duplicate numbering, without raw addresses) separately from playback devices, including independent **Bluetooth LE Audio** input/output when supported and an explicit, non-persisted **Bluetooth call (use headset microphone)** output option for classic SCO headsets (never auto-selected; releases call mode on switch-back, disconnect, or output failure). Losing an explicit microphone returns to automatic input; Bluetooth output loss retains safety muting.
- **Actual audio devices panel and timing diagnostics:** Added a read-only **Audio devices in use** panel (under both Input and output devices and Voice playback, reporting Bluetooth media A2DP, Bluetooth call SCO, and Bluetooth LE Audio) and redacted timing buckets/device categories in offline audio diagnostics (exact UDP timing remains in the separate local TS3j QA build).
- **Debug/QA desktop INI preview boundary:** Debug and opt-in QA builds can preview and confirm single desktop TS3 `.ini` imports separately from encrypted `.ts3mbak` backups; standard release builds keep desktop INI import disabled by default.

### Changed

- **Voice playback default:** Unset installations now default to **Stability first** without overwriting previously saved profiles.
- **Settings and Identity UI:** Direct **Create encrypted backup** and **Restore from backup** actions on **Identity and backups**; unified switches, choice cards, status readouts, and action layouts across Settings with narrow-screen and large-font reflow.
- **Safe bookmark connect:** Bookmark **Connect now** will not tear down or replace an active session.
- **Backup exclusions:** Included playback and update DataStores in Android backup/device-transfer exclusion rules.

### Fixed

- **Wi-Fi ↔ mobile data handoff and clone-limit (`521`) recovery:** Hold the original server session briefly (up to 2 seconds) during unblocked default-network drops and probe it on the new network to continue without reconnecting when possible. Fixed a ts3j initialization race that masked server rejections (including error `521`) as generic interrupts; a confirmed network-switch reconnect hitting `521` now waits 60 seconds and retries once cleanly instead of failing in a fast loop.
- **Bluetooth and playback safeguards:** Continuously detect unnotified Bluetooth auto-route fallbacks at output boundaries, cleanly retire idle delayed Bluetooth tracks, bound stale-packet eviction to 360 ms, distinguish expired voice from stalled outputs, and move local microphone trial cleanup and diagnostics I/O off the main thread.
- **Session exit, reconnect, and concurrency hardening:** Preserve user microphone settings and diagnostics across user disconnects; bound exit reclamation and safely recover from stale or failed cleanup without leaving connections stuck; preserve a second disconnect during reconnect handoff; stop obsolete callbacks from interrupting replacement sessions or reopening completed disconnects; ensure capture-release failures still run playback and route cleanup.
- **Channel, bookmark, download, and notification reliability:** Bound channel subscription and channel move waits without repeating unconfirmed moves; preserve the existing bookmark archive if a save exceeds its size limit; block floating capture while a local microphone trial owns input; keep verified downloads across screen recreation and warn with retry-to-new-destination on potentially incomplete writes; isolate per-operation diagnostic exports; recover only complete committed diagnostic checkpoints, report missed playback generations, and avoid blocking service teardown on disk writes; reconcile final notification actions after rapid updates and prevent retired services from restarting playback.
- **Chat history clock rollback safety:** Preserve saved chat history across device clock rollbacks, verify writability before retrying, and immediately free queue capacity when clearing the archive.
- **File transfer and handshake compatibility:** Accept empty, wildcard, and dual-stack multi-address server download offers via offline numeric validation against the active peer address; add bounded retries for recognized handshake unsigned-width errors while keeping pinned `ts3mobile-1`.

### 中文摘要（1.3.0 对比 1.2.0）

- **新增功能**：标准构建内置连接浮窗 PTT（标准／极简样式、紧凑发言栏、通知召回、可选 Android 12+ 退后台自动显示）；新增 **输入与输出设备** 页面支持分别选择麦克风（标注内置位置并编号）与播放设备，支持独立选择 **蓝牙 LE Audio** 输入／输出与手动开启 **蓝牙通话（使用耳机麦克风）**（绝不自动启用或跨会话保存）；支持只读频道文件与同服聊天附件校验后下载（限 20 MiB）及用户头像／频道图标预览；新增默认关闭的本地加密聊天历史（7 天 / 500 条 / 512 KiB 配额）、基础 BBCode 展示与外链核对；收藏支持改址／改频道凭据隔离与离线保存频道列表；新增「设置 → 帮助与关于 → 功能帮助」按需引导；语音播放默认采用稳定优先（不覆盖旧设置），并新增只读「实际使用的音频设备」面板（含蓝牙 A2DP / SCO / LE Audio）与脱敏计时诊断；身份与备份及各项设置完成交互统一与大字号／窄屏适配；桌面 INI 导入在标准正式包中默认关闭。
- **重点修复与加固**：短暂切网（Wi-Fi ↔ 移动数据）优先探测并保留原服务器会话，修复握手拒绝（含 `521` 同身份限制）被中断掩盖的问题并优化切网重连恢复；加强无回调蓝牙回退防护、空闲延迟音轨回收、360 ms 过期包淘汰及主线程 I/O 解耦；加固会话退出／重连并发与频道切换超时保护，确保主动断开保留麦克风参数与诊断记录，修复聊天历史时钟回拨、验证文件重建保存、收藏超限保旧档、通知最终状态同步与备份排除规则。

## 1.2.0 — 2026-11-20

- Mix incoming voice with foreground media without taking audio focus or entering
  Android's communication mode. Prefer the phone microphone for Bluetooth listening.
- Protect the first utterance while a confirmed Bluetooth route comes out of standby,
  without delaying ready outputs or weakening the safety mute on route loss.
- Add Balanced and Stability first receive profiles under Voice playback. Saving a
  profile resets listening immediately without disconnecting or restarting capture.
- Open, paste and share TeamSpeak server/channel invites with explicit confirmation
  and no link credentials or automatic form updates.
- Keep session actions in a shorter More menu, and find microphone, notifications,
  appearance, identity, diagnostics and update options on a dedicated Settings page.
- Test the microphone before or after connecting, without playback, encoding,
  or sending voice. An active call still requires turning its microphone off first.
- Preview all three appearance choices in distinct cards, and open background
  voice and diagnostics as full-screen settings pages. Use visible buttons or
  full-row targets in subpages, while retaining compact borderless channel controls.
- Use the same fixed back arrow for identity backups and updates. Remove redundant
  captions from settings rows and theme choices, retaining status and safety notices.
- Use a compact, borderless chat conversation selector with a single touch target
  spanning the icon, title and chevron.
- Adjust microphone input volume from a vertical slider in the bottom voice
  controls. The shortcut uses the same saved setting and never enables the mic.
- Use Disconnect and Mute or Resume listening directly in the connection
  notification. The default connection channel uses normal importance without
  sound or vibration. Headset protection still requires checking the route in
  the app.
- Keep a confirmed Bluetooth playback track through short audio gaps to reduce
  interruptions from repeated track creation. Route loss still stops playback.
- Load the bounded (up to 1 MiB) audio diagnostics archive off the service's main
  thread and keep the process-owned reader shared across service replacement.
- Publish the enforced retention limits in the audio diagnostics export and derive
  them from a single source.
- Give one update check a shared 20-second budget, cap each request at 10 seconds,
  and report BUILDINFO transport failures as server errors instead of inconsistent
  release metadata.

## 1.1.0 — 2026-11-09

VersionCode 15 integrates the previously staged improvements. The official package and
public certificate are retained. See [release acceptance](docs/release/1.1.0/CHECKLIST.md)
for final artifact, CI and physical-upgrade scope. Weak-network audio interruption remains
an open diagnostic investigation.

- Retain offline audio receive/playback snapshots and route/focus events across
  disconnect/reopening; add interruption marks and JSON file export. Keep the
  existing report fields and clarify that callback rejection is not network loss.
- Add a manual GitHub release checker with a remembered prerelease choice,
  versionCode comparison, release notes and explicit browser downloads.
- Keep update-page close and full-note collapse controls fixed above scrolling
  content; render Markdown release notes and separate channel, result and note cards.
- Distinguish idle Bluetooth SCO suspension from headset loss. Restore the selected
  headset after playback obtains focus, while preserving speaker fallback protection.
- Refine visual hierarchy with grouped microphone settings, a shared live-level/
  threshold track, structured search rows, left/right chat bubbles and centered
  system notes. Keep sending, capture and persistence rules unchanged.

- Preserve each chat's reading position across tabs; remember microphone tuning;
  save the current channel in bookmarks and offer an explicit channel Join action.
- Add private-message notifications with stale-click protection and bounded live
  microphone-level feedback during existing capture.
- Add verified encrypted `.ts3mbak` identity backup, explicit import/replacement and
  local rollback. Preserve existing encrypted storage and keys; desktop identity formats are unsupported.
- Keep unrelated participants' valid unmixed audio and decoder state when muting
  one participant. Output still retires safely; physical listening gaps remain unverified.
- Add persistent Light/Dark/System appearance, keep Light when unset, and fix
  dialog actions obscured by a settled software keyboard.
- Extract session-bound connection monitoring while preserving existing timing,
  reconnect policy and coordinator ownership. Expand offline CI regressions.

R4 local acceptance, before the UI follow-up: 736 JVM and 228 Android passes, with two external-fixture
tests skipped; four fresh API35 ARM64 emulator scenarios passed. See the
[R4 record](docs/testing/IMPROVEMENT_R4_2026-11-07_ZH.md) for exact artifacts, upgrade
and 16-KiB scope. Physical devices, live servers and production-signed upgrades
were outside this round.
The subsequent UI changes have their own [validation record](docs/testing/UI_HIERARCHY_2026-11-08_ZH.md).

## 1.0.0 reissue — 2026-11-05

The maintainer withdrew the original code 13 release after an audio regression and
explicitly requested reuse of `v1.0.0`. The replacement keeps versionName `1.0.0`
and the public signing certificate, increases versionCode to **14**, and retargets
the tag to the reviewed fix. Download the APK and checksums again; old code 13
files and cached source archives do not identify this build.

- Keep absolute 10 ms playback deadlines across bounded scheduler stalls instead
  of permanently slowing media consumption and repeatedly discarding buffered PCM.
- Treat arrivals newer than the worker's time snapshot as fresh, not expired;
  avoid invalidating a talker's buffered audio because of a negative computed age.
- Add 11 independent regression tests, including complete playback-chain traces.
  The fresh JVM suite contains 562 passing tests. Device recordings and the
  maintainer's improved-listening confirmation apply to the debug fix, not an
  unperformed release-APK acoustic acceptance.
- Preserve codec settings, receive-budget limits, protocol, permissions and data
  formats. Remaining physical Bluetooth, background/load and real-data upgrade
  coverage is not promoted to a pass.

See the [reissue record](docs/release/1.0.0/REISSUE_2026-11-05.md) and
[audio investigation](docs/testing/AUDIO_PLAYBACK_REGRESSION_2026-11-05_ZH.md).
This is an explicitly authorized exception to the normal immutable-tag policy,
not a convention for future releases.

## 1.0.0 — 2026-11-04

Tag: [`v1.0.0`](https://github.com/monet4070/ts3-mobile/releases/tag/v1.0.0),
versionCode 13. The signed APK keeps the public 0.11.1-m10 certificate; an API 35
emulator upgrade retained the UID and synthetic private files, preferences and
Keystore ciphertext. Physical-device coverage and remaining checks are disclosed
in [compatibility](docs/COMPATIBILITY.md) and the
[release decision](docs/decisions/0021-stable-release-acceptance.md).
[中文 Release 文案](docs/release/1.0.0/RELEASE_NOTES_ZH.md) ·
[English release copy](docs/release/1.0.0/RELEASE_NOTES.md).

### Added

- Channel and private chat with independent drafts, unread positions, copy,
  identity-aware targets and explicit send results; no automatic retry.
- Named encrypted server bookmarks, optional default channel/password storage,
  per-entry revision guards and explicit disconnect before switching.
- Channel-member poke shortcut, optional reason, private history, in-app receive
  notices and generic background notifications without sender/reason content.
- Away/message and server-visible mute synchronization, local channel/user
  search, and a project repository menu entry.
- Microphone input gain, RMS volume gate, RNNoise and device AEC controls.
- Bilingual user guides, install/upgrade instructions, troubleshooting, support,
  compatibility matrix and first stable release/signing documentation.

### Changed

- Warm elevated surfaces in both palettes; clearer connection/session hierarchy,
  compact navigation, fine poke/away icons and large-text/keyboard layouts.
- Bookmark cards separate the primary Connect action from management menus;
  Add remains outside scrolling, and the editor groups optional settings.
- Poking preserves the current page and conversation with brief result feedback.
- Build official pinned Opus 1.6.1 for four ABIs; improve receive buffering,
  bounded queues, mixing/limiting, gain transitions and audio resource lifetimes.
- Keep chat through ordinary reconnect, clear it on manual/new/terminal sessions
  and reject stale session/target callbacks.

### Fixed

- Automatically select available Bluetooth communication headsets. Mute listening
  on device removal, Bluetooth fallback or failed route restoration; reconnecting
  selects the headset without clearing the safety mute. Resume listening manually.
- Accept incoming pokes that omit the optional reason; add background alerts
  and cleanup/deduplication across visibility and session boundaries.
- Restore chat availability after channel restoration; prevent old channel work
  from replacing a new connection's restore settings.
- Refresh permission-derived microphone mute and avoid duplicate roster keys
  when several clients use the same identity.
- Bound audio recovery/focus retries, preserve microphone teardown ownership,
  invalidate old route/capture data and improve playback failure feedback.

### Removed and limits

- Remove channel-detail entry points; expansion, joining and search remain.
- Default packages exclude the optional APM experiment. Identity export,
  Whisper, file transfer, administration and multi-server tabs remain absent.
- Tested coverage and remaining physical-device checks are recorded in
  [compatibility](docs/COMPATIBILITY.md); automated results do not establish
  acoustic behavior on every phone or headset.

### 中文摘要

首个稳定版 1.0.0（versionCode 13）于 2026-11-04 发布，带来频道/私聊、独立草稿与未读、
服务器加密收藏、戳一下及后台提醒、暂离与状态同步、界面优化和 Opus 1.6.1 音频改进。
蓝牙通话耳机自动选择，断开或意外回退时收听静音，重连后需手动恢复。
沿用公开 0.11.1-m10 证书，模拟器保留数据升级通过；最终包蓝牙真机复核和第二设备覆盖仍待补齐。
完整[中文发布说明](docs/release/1.0.0/RELEASE_NOTES_ZH.md)与英文说明同步维护。

Detailed pre-1.0 implementation notes are preserved in the
[development archive](docs/release/DEVELOPMENT_NOTES_PRE_1_0.md).

## 0.11.1-m10 — 2026-10-18

- Fix the minified Release crash when reading an existing TeamSpeak identity
  (#3), preserving ini4j reflection constructors and adding an actual APK smoke
  check to CI. No identity reset or app-data deletion is required.
- Preserve active voice transmission across temporarily empty encoded queues.
- Stop automatic retries after identity connection-limit refusals; show localized
  wait/manual-retry guidance and keep ordinary network recovery automatic.
- Prioritize server exit before audio cleanup, preserving server-confirmed results.
  OEM task killing can still bypass task-removal callbacks: disconnect explicitly.
- Remember the last address, port, nickname and server password with a separate
  Keystore-backed AES-GCM snapshot, excluded from Android backup/transfer.
- Refresh the warm cream UI, emphasize Disconnect next to the server and move
  diagnostics/background checks into More options.
- Include successful endpoint history, network-switch/silent-loss recovery,
  bounded background power handling and privacy-safe persistent diagnostics
  added since the previous published M10 build.
- Local verification: 261 JVM tests, 28 offline UI tests, minified APK identity/INI
  smoke and two live-server Release connections/server-confirmed exits on Android 16.
  Actual voice listening, long-duration Bluetooth and Android 14 acceptance remain open.

## Earlier milestone development notes

### Added

- A warm cream Compose interface with terracotta accents and licensed Lucide
  outline icons, retaining server history, background voice checks and the
  microphone-paused state from the latest connection implementation.

- English as the default UI language with Simplified Chinese kept under
  `values-zh/`. All user-facing text now lives in string resources, and the
  service and audio layers emit typed `UserMessage` / `AudioRoutingError`
  values that are resolved to text at the Android boundary (ADR-0006).
  The English wording follows @polleyr's `fb_localization_english` branch.
- High-volume 16-bit voice packet sequence regression coverage.
- Repeated reconnect backoff verification and a 60-second native Opus device soak.
- A privacy-safe M10 physical-device stability and audio test matrix.
- A thread-safe session-generation gate with concurrent stale-callback tests.
- Device coverage that verifies route selection reaches Android's active
  communication device and that playback uses the voice-communication strategy.
- Audio-focus policy and device arbitration regression coverage for transient
  interruptions and recovery.
- A focused channel-restore policy with password-preservation regression cases.
- Protocol session-generation gating that rejects stale ts3j snapshot and voice
  callbacks during reconnect races.
- Atomic connection-attempt status ordering so asynchronous protocol failures
  cannot be overwritten by a racing connected notification.
- A narrow internal ts3j socket port with fake-backed facade race regression tests;
  the public session-client construction remains unchanged.
- An M11 release checklist and privacy-safe local build-environment diagnostic
  covering the required Java, Android SDK and UDP bind prerequisites.

### Fixed

- Keep a voice talkspurt active across temporary encoded-frame queue gaps; only
  an explicit capture stop emits the end marker. Exercise the actual pinned
  ts3j sender with offline datagram fixtures.

- Send the captured session's exit before audio cleanup or session-mutex waiting
  consumes its budget; preserve server confirmation when later cleanup times out
  or fails. Xiaomi Android 16 testing confirms that launcher process killing can
  still precede the task-removal callback; this is not a guaranteed swipe exit.

- Release connection failure while reading a TeamSpeak identity: preserve ini4j's
  reflective parser, builder and formatter instead of only its public `Ini` entry
  point (#3). CI now builds release and checks offline identity/INI roundtrips
  against the actual minified APK.

- Password-protected servers rejected the connection because the server password
  was handed to ts3j in plaintext. ts3j forwards `client_server_password`
  verbatim, so it now receives the TeamSpeak Base64(SHA1) representation.
  Thanks to @polleyr for the report and fix (#1).
- Removed an accidentally pasted SVG data-URI line from the packet-sequence
  unwrapper test that broke Kotlin compilation.
- The build-environment check no longer aborts on Windows PowerShell 5.1 when
  `java -version` writes its version banner to stderr.
- The repository privacy scan no longer fails when a tracked file is deleted
  in the working tree but not yet committed.

### Changed

- Stop automatic retries after identity connection-limit refusals. Localized
  guidance recommends waiting at least 60 seconds before manual retry, explains
  temporary bans from repeated attempts, and recommends explicit disconnect
  before task removal. Ordinary network recovery remains automatic.
- Move diagnostics/background checks to More options; emphasize Disconnect to
  the right of the connected server information.
- Restore the last address, port, nickname and server password from a separate
  Keystore-backed AES-GCM form snapshot, excluded from backup. Existing identity
  and successful endpoint history formats remain unchanged.

- Completed the architecture decomposition plan for the oversized first-party
  files: the reconnect loop and channel-restore bookkeeping moved out of
  ConnectionCoordinator into ReconnectEngine and ChannelRestoreTracker
  (678 to 568 lines), ts3j event-to-snapshot mapping moved into
  Ts3jEventAdapter (Ts3jSessionClient 487 to 405 lines), and the microphone
  effect chain and measurement bookkeeping moved into MicrophoneAudioEffects
  and CaptureSessionStats (OpusMicrophoneCapture 373 to 275 lines, now below
  the review boundary). All existing tests pass unchanged; the tracker and
  stats gained dedicated JVM tests.
- Extracted the per-talker jitter/reordering/concealment pipeline from
  OpusAudioPlayer into a JVM-testable TalkerJitterPipeline behind an
  OpusPacketDecoder port (the native decoder remains the production
  implementation); OpusAudioPlayer dropped from 668 to 492 lines with frame
  timing unchanged, and the reordering, duplicate/stale rejection,
  initial-hold gating, talkspurt-finish and packet-concealment behavior now
  has fake-decoder unit coverage.
- Extracted the connection/reconnect state machine from TeamSpeakService into
  a JVM-testable ConnectionCoordinator behind an internal host seam, per
  ADR-0005; TeamSpeakService dropped from 1018 to 494 lines and now owns only
  the binder, notification, participant settings and components. The
  coordinator is covered by new fake-host unit tests for stale-callback
  rejection, user disconnect, network-driven reconnect and terminal failure.
- Consolidated the duplicated sanitized failure-type logging helper into the
  protocol module as a public API; the audio module now imports the single
  implementation instead of maintaining a byte-identical copy.
- Split the Compose connection, connected-session, channel, participant,
  microphone, diagnostics and top-level screen surfaces into focused files.
- Moved microphone permission, push-to-talk intent, serialized capture lifecycle
  and failure recovery into a focused controller with a unit-tested capture
  decision policy.
- Route remote voice through Android's voice-communication audio strategy so
  earpiece, speaker and communication-device selection affect actual playback.
- Isolated audio-focus signal classification so unknown framework callbacks do
  not unexpectedly mute playback.
- Isolated channel restore decisions from the foreground service so reconnect
  callbacks cannot overwrite a pending password target.
- Bound channel-switch snapshot updates to the socket generation that performed
  the blocking join, preventing an old session from changing a replacement session.

## [0.10.0-m9] - 2026-08-15

### Added

- In-app connection diagnostics with thread-safe counters and a redacted JSON export.
- Protocol event fixtures and mapping regression tests that do not require an online server.
- Repository architecture documentation, decision records, configuration example,
  root AI/maintainability policy, and a Kotlin formatting gate.

### Changed

- Split microphone mode, participant audio settings, protocol mapping, and diagnostics
  into focused production files.
- Sanitized protocol and audio logs so they contain failure types instead of server,
  participant, password, or exception-message data.
- CI now checks Kotlin formatting before tests, Android Lint, and assembly.

## [0.9.0-m8] - 2026-08-10

### Added

- Expandable channel rows with direct member rosters.
- Single-tap expansion and double-tap channel joining.
- Password prompt for protected channels reached by double tap.
- Public-repository license, notices, privacy and security policies,
  contribution guidance, templates, and CI configuration.

### Changed

- The current channel expands automatically after connection or a channel move.
- Channel member rows expose talking, microphone-muted, output-muted, and own
  client states.

## [0.8.0-m7] - 2026-08-09

### Added

- Per-user mute and 0-200% playback gain keyed by stable TeamSpeak identity.

## Earlier milestones

M0-M6 established ts3j protocol connectivity, foreground lifecycle,
bidirectional Opus audio, RNNoise denoising, microphone modes, audio routing,
reconnection, and channel switching.
