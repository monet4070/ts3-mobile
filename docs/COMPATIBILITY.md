# 兼容性与验证范围 / Compatibility and Validation

[English](#english) · [1.4.0 更新说明](release/1.4.0/RELEASE_NOTES_ZH.md) · [安装与升级](INSTALLATION.md) · [验收状态与发版门禁](release/CANDIDATE_STATUS_2026-12-10.md)

本页说明 **TS3 Mobile 1.4.0（versionCode 19）** 的平台要求、协议范围、当前已验证范围与已知使用边界。未执行的真机测试不记为通过；各版本最终签名工件的精确门禁以[验收状态](release/CANDIDATE_STATUS_2026-12-10.md)与[发布资料索引](release/README.md)为准。

## 平台与协议范围（1.4.0）

| 项目 | 支持范围与边界 |
| --- | --- |
| 最低系统要求 | Android 8.0（API 26）及以上；Android 8/9 暂无本轮真机实测验收 |
| 主要验收环境 | Android 15（API 35）模拟器与小米 14（Android 16 / API 36）；单台真机不代表全部厂商 ROM |
| CPU 架构与对齐 | 通用 APK 包含 `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64`；ZIP 与 64 位 ELF LOAD 满足 16 KiB 对齐（32 位 NDK `libc++` 仍为 4 KiB） |
| 服务端协议 | TeamSpeak 3 完整客户端协议（基于固定 `ts3mobile-1` 版本的 `ts3j` 适配）；非 ServerQuery，不承诺 TS5/TS6 全功能兼容 |
| 语音编解码 | 官方 Opus 1.6.1（语音／音乐接收与 Opus 语音发送）与 RNNoise 降噪；不承诺旧编码或服务器插件兼容 |
| 活动会话数 | 同时保持一个活动服务器会话；切换服务器前需先断开 |
| 界面语言 | 简体中文、English（随 Android 系统／应用语言环境自动切换，无应用内切换按钮） |

## 1.4.0 验证范围与剩余门禁

| 领域 | 已完成的验证证据 | 保留边界（尚未代签） |
| --- | --- | --- |
| 自动化与软件回归 | PR #34（`e3b0e5d`）通过 [GitHub Linux/x86_64 Android CI（#48360542667）](https://github.com/monet4070/ts3-mobile/actions/runs/48360542667)（23m01s，含 ktlint、隐私扫描、Python 工具 34/34、Opus 48 组合、三模块 JVM 1,235 项、TS3j 回退构建、Lint、Release 探针以及 API 35 模拟器 45 项音频与 408 项应用测试） | CI 与模拟器结果不代替真机全场景验收 |
| 文件上传、头像与应用内更新 | 本机 TeamSpeak Server 3.13.7 夹具实测通过频道文件正常上传、完整覆盖、中途取消保留原件逐字节一致、密码频道、权限拒绝与头像往返；API 35 模拟器实测通过系统选择器旋转恢复以及同调试签名 `1.4.0 (19) → 测试包 (20)` 的权限杀进程续装、取消不重复建页、缓存复用与覆盖后自动清理 | 正式签名包上的真实 GitHub Releases 下载链路及主流国产 ROM 安装器行为待发版后实机复验 |
| 签名与保留数据升级 | 沿用 `io.github.ts3mobile.app` 与公开证书 `e2391024…`，`versionCode` 递增至 `19`，四 ABI 与 16 KiB 对齐要求保持不变；最终签名包升级冒烟与摘要以发布资产 `BUILDINFO.json` 与 `SHA256SUMS.txt` 为准 | 从官方 `1.3.1 (18)` 到正式签名 `1.4.0 (19)` 的真实用户数据真机覆盖升级留作发布验收项 |
| 蓝牙、切网与浮窗真机 | 继承 1.3.1 已验证的标准蓝牙输出、8 秒切网宽限与浮窗长空闲架构；1.4.0 新增提示音蓝牙防外放互斥、优先发言人闪避、单人音量持久化与浮窗贴边／透明度／一键静音 | 真机蓝牙路由、厂商后台保活及 Android 8–11 覆盖仍待实机验收 |

详细数据与逐条放行条件见[1.4.0 验证记录与发版门禁](release/CANDIDATE_STATUS_2026-12-10.md)与[1.3.1 验证记录](release/CANDIDATE_STATUS_2026-12-06.md)。

## 已知使用限制（1.4.0）

- **蓝牙安全静音与系统缓冲**：设备断开或蓝牙自动回退（含无回调回退）会立即触发收听安全静音，重连后需手动确认路由再恢复。Android / HAL 在回调到达前可能将已缓冲 PCM 送往扬声器，软件无法保证所有机型零瞬时外放。
- **厂商后台与划卡杀进程**：部分厂商 ROM 清理最近任务会跳过退出回调，请在应用或通知栏使用 **断开连接**；Android 通知权限、频道设置、勿扰与省电策略可能抑制提醒或限制长时后台。
- **语音与音频设备**：音量门控在安静时持续采集；设备回声消除（AEC）效果因机型与路由而异；默认蓝牙媒体模式下自动麦克风优先使用手机麦克风，也可在 **设置 → 收听与输出** 或 **麦克风设置** 手动选择 LE Audio 耳机麦或传统 **蓝牙通话（使用耳机麦克风）**（传统通话模式音质可能下降，且 LE Audio 双工与传统 SCO 实机听感仍待不同机型与耳机验证，见 [ADR-0039](decisions/0039-media-friendly-voice.md)）。提示音受总收听静音、蓝牙安全静音与未确认蓝牙路由严格拦截，此时仅触发触觉。
- **切网保活边界**：短暂默认网络丢失时先保留原会话最多 8 秒并在已连接状态下容忍切网瞬间的瞬时 UDP 路由错误，待新网络就绪后探测原会话，但能否跨网络无缝续用仍取决于服务端与网络路径；无法维持时会走正常断线恢复。
- **文件、头像、聊天与历史边界**：频道文件上传与下载以及同服聊天附件单文件上限均为 20 MiB，受服务器权限与配额约束（不支持自动下载或跨服取件）；头像会重编码为不超过 180 KiB 的 JPEG，服务端可能保留已上传副本。实时聊天仅存服务内存，可选本地聊天历史默认关闭（最近 7 天 / 500 条 / 512 KiB 限额，无云同步），且无已读回执。
- **应用内更新边界**：1.4.0 起兼容官方更新可在应用内从 GitHub Releases 下载、校验 SHA-256 与签名后调起系统 `PackageInstaller`（1.3.1 升级到 1.4.0 仍走浏览器下载）；始终保留浏览器下载兜底，绝不后台轮询或静默安装。
- **身份与暂未提供能力**：`.ts3mbak` 身份备份不包含收藏与连接表单；标准正式包不含桌面 `.ini` 导入、Whisper、服务器管理、多服务器标签页或可选 APM 实验库。
- **协议依赖**：1.4.0 保持固定 `ts3mobile-1` 依赖（见 [ADR-0004](decisions/0004-take-ownership-of-ts3j-dependency.md)）；构建时如 JitPack 不可用，可按[贡献指南](../CONTRIBUTING.md)执行离线源码回退构建。

---

## English

[简体中文](#兼容性与验证范围--compatibility-and-validation) · [1.4.0 Release Notes](release/1.4.0/RELEASE_NOTES.md) · [Installation & Upgrades](INSTALLATION.md#english) · [Verification Status](release/CANDIDATE_STATUS_2026-12-10.md)

This page records platform requirements, protocol scope, verified coverage, and known limits for **TS3 Mobile 1.4.0 (versionCode 19)**. Unperformed physical-device checks are never reported as passes; exact release-gate status for the final signed artifact is tracked in [1.4.0 Verification Status](release/CANDIDATE_STATUS_2026-12-10.md) and the [Releases Index](release/README.md).

### Platform and protocol scope (1.4.0)

| Area | Scope and limits |
| --- | --- |
| Minimum Android version | Android 8.0 (API 26)+; Android 8/9 have not been physically accepted in this cycle |
| Primary test environments | Android 15 (API 35) emulators and Xiaomi 14 (Android 16 / API 36); single-device tests do not generalize to all OEM ROMs |
| Packaged ABIs & alignment | Universal APK with `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`; ZIP and 64-bit ELF LOAD segments are 16 KiB aligned (32-bit NDK `libc++` remains 4 KiB) |
| Server protocol | Full TeamSpeak 3 client protocol via pinned `ts3mobile-1` (`ts3j`); not ServerQuery, and no full TS5/TS6 compatibility claim |
| Voice codecs | Official Opus 1.6.1 (voice/music receive and voice send) and RNNoise; no legacy-codec or server-plugin guarantee |
| Active sessions | One active server session at a time; disconnect before switching servers |
| Languages | English and Simplified Chinese, selected from Android system/app locale (no in-app switcher) |

### 1.4.0 verification coverage and open gates

| Area | Verified evidence | Remaining limits |
| --- | --- | --- |
| Automated regressions | PR #34 (`e3b0e5d`) passed [GitHub Linux/x86_64 Android CI (#48360542667)](https://github.com/monet4070/ts3-mobile/actions/runs/48360542667) (23m01s: ktlint, privacy scan, Python tools 34/34, Opus 48-case compat, 1,235 JVM tests, TS3j fallback build, Lint, release probes, plus API 35 emulator 45 audio and 408 app instrumentation tests) | CI and emulator runs do not substitute for full physical-device coverage |
| Uploads, avatars & in-app updates | Local TeamSpeak Server 3.13.7 fixture verified normal uploads, full overwrite, byte-exact original preservation after mid-transfer cancel, passworded channels, permission denials, and avatar round-trip; API 35 emulator verified picker rotation survival and same-debug-signer `1.4.0 (19) → test APK (20)` process-kill permission resume, cancel without duplicate Activity, cache reuse, and post-upgrade cleanup | Live GitHub Release download on the final signed APK and OEM ROM package installer variations remain to be verified on physical devices |
| Signing & upgrades | Keeps `io.github.ts3mobile.app` and public cert `e2391024…`, increments `versionCode` to `19`, and preserves 4-ABI packaging and 16 KiB alignment; final digests are published in `BUILDINFO.json` and `SHA256SUMS.txt` | Physical-device in-place upgrade from official `1.3.1 (18)` to signed `1.4.0 (19)` with real user data remains a release acceptance check |
| Physical Bluetooth, handoff & floating PTT | Retains 1.3.1's verified standard Bluetooth output, 8-second handoff grace, and split floating-PTT lifecycle; adds sound-cue Bluetooth safety-mute gating, priority speaker ducking, persistent per-user audio, and floating PTT ergonomics | Physical-device Bluetooth routing, OEM background keep-alive, and Android 8–11 coverage remain open gates |

### Known limits (1.4.0)

- **Bluetooth safety mute & HAL buffering:** Headset removal or unexpected Bluetooth route fallback (including unnotified auto-route fallbacks) triggers a listening safety mute; confirm the route and unmute manually after reconnecting. Android/HAL may play already-buffered PCM on speaker before callbacks arrive, so zero transient speaker output cannot be guaranteed on every phone.
- **OEM task killers & background policies:** Swiping the app from Recents can kill the process before exit callbacks run—disconnect via the app or connection notification. Android notification permissions, channel settings, Do Not Disturb, and OEM battery policies can limit background sessions or alerts.
- **Voice & audio hardware:** Volume gate captures continuously during silence; real device AEC effectiveness varies by phone and route; in default Bluetooth media mode, automatic microphone prefers the phone mic, while **Settings → Listening and output** / **Microphone settings** allow manually choosing an LE Audio headset mic or explicit **Bluetooth call (use headset microphone)** (classic call mode may lower audio quality, and physical-device LE Audio duplex / SCO acoustics still require hardware verification; see [ADR-0039](decisions/0039-media-friendly-voice.md)). Sound cues are strictly suppressed to haptics-only whenever playback mute, Bluetooth safety mute, or an unconfirmed Bluetooth route is active.
- **Network handoff boundaries:** Brief default-network drops (up to 8 seconds) hold the original session, tolerate transient UDP routing errors while established, and probe the server once a usable network returns, but whether the server accepts continuation across path/IP changes still depends on server and network behavior; normal reconnect runs if continuation fails.
- **Files, avatars, chat & history boundaries:** Channel file uploads/downloads and same-server chat attachments are capped at **20 MiB per file** and governed by server permissions and quotas (no automatic downloads or cross-server retrieval); avatars re-encode to JPEG up to 180 KiB and the server may retain uploaded copies. Live chat is memory-only with no read receipts; opt-in local chat history is off by default (7 days / 500 messages / 512 KiB limit, no cloud sync).
- **In-app update boundaries:** Starting from 1.4.0, compatible official upgrades can download from GitHub Releases, verify SHA-256 and signing certificates, and launch Android's `PackageInstaller` directly inside the app (upgrading from 1.3.1 to 1.4.0 still uses the browser download path); browser fallback always remains available, with no background polling or silent installation.
- **Identity & out-of-scope features:** `.ts3mbak` identity backups exclude bookmarks and connection forms. Desktop `.ini` import, Whisper, server administration, multi-server tabs, and the optional APM experiment are outside standard release builds.
- **Protocol dependency:** 1.4.0 keeps pinned `ts3mobile-1` ([ADR-0004](decisions/0004-take-ownership-of-ts3j-dependency.md)); if JitPack is unavailable when building from source, see [Contributing](../CONTRIBUTING.md) for the offline TS3j source fallback.

---

## 历史版本验收归档 / Historical Release Validation

- **1.3.1（code 18，2026-12-07）**：[中文发布说明](release/1.3.1/RELEASE_NOTES_ZH.md) · [English Release Notes](release/1.3.1/RELEASE_NOTES.md) · [验收状态](release/CANDIDATE_STATUS_2026-12-06.md)
- **1.3.0（code 17，2026-11-28）**：[中文发布说明](release/1.3.0/RELEASE_NOTES_ZH.md) · [English Release Notes](release/1.3.0/RELEASE_NOTES.md) · [验收状态](release/CANDIDATE_STATUS_2026-11-25.md)

- **1.2.0（code 16，2026-11-20）**：[中文发布说明](release/1.2.0/RELEASE_NOTES_ZH.md) · [English Release Notes](release/1.2.0/RELEASE_NOTES.md)
- **1.1.0（code 15，2026-11-09）**：[1.1.0 发布清单与验收](release/1.1.0/CHECKLIST.md) · [R4 候选验收](testing/IMPROVEMENT_R4_2026-11-07_ZH.md)
- **1.0.0（code 14 重发，2026-11-05）**：[重发记录](release/1.0.0/REISSUE_2026-11-05.md) · [1.0.0 发布清单](release/1.0.0/CHECKLIST.md) · [ADR-0021 稳定版发布决定](decisions/0021-stable-release-acceptance.md)
- **历史界面截图说明**：[文档截图索引](images/README.md)（仅展示界面，不扩大实机验收范围）
