# 兼容性与验证范围 / Compatibility and Validation

[English](#english) · [1.3.1 更新说明](release/1.3.1/RELEASE_NOTES_ZH.md) · [安装与升级](INSTALLATION.md) · [验收状态与发版门禁](release/CANDIDATE_STATUS_2026-12-06.md)

本页说明 **TS3 Mobile 1.3.1（versionCode 18）** 的平台要求、协议范围、当前已验证范围与已知使用边界。未执行的真机测试不记为通过；各版本最终签名工件的精确门禁以[验收状态](release/CANDIDATE_STATUS_2026-12-06.md)与[发布资料索引](release/README.md)为准。

## 平台与协议范围（1.3.1）

| 项目 | 支持范围与边界 |
| --- | --- |
| 最低系统要求 | Android 8.0（API 26）及以上；Android 8/9 暂无本轮真机实测验收 |
| 主要验收环境 | Android 15（API 35）模拟器与小米 14（Android 16 / API 36）；单台真机不代表全部厂商 ROM |
| CPU 架构与对齐 | 通用 APK 包含 `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64`；ZIP 与 64 位 ELF LOAD 满足 16 KiB 对齐（32 位 NDK `libc++` 仍为 4 KiB） |
| 服务端协议 | TeamSpeak 3 完整客户端协议（基于固定 `ts3mobile-1` 版本的 `ts3j` 适配）；非 ServerQuery，不承诺 TS5/TS6 全功能兼容 |
| 语音编解码 | 官方 Opus 1.6.1（语音／音乐接收与 Opus 语音发送）与 RNNoise 降噪；不承诺旧编码或服务器插件兼容 |
| 活动会话数 | 同时保持一个活动服务器会话；切换服务器前需先断开 |
| 界面语言 | 简体中文、English（随 Android 系统／应用语言环境自动切换，无应用内切换按钮） |

## 1.3.1 验证范围与剩余门禁

| 领域 | 已完成的验证证据 | 保留边界（尚未代签） |
| --- | --- | --- |
| 自动化与软件回归 | PR #33（`327b8eb`）通过 [GitHub Linux/x86_64 Android CI（#47733055296）](https://github.com/monet4070/ts3-mobile/actions/runs/47733055296)（含 ktlint、隐私扫描、三模块 JVM 1,111 项、TS3j 回退构建、Lint 与 API 35 模拟器全套回归）；2026-12-05 边界复审在 Android 11 / 15 模拟器各通过 45 项音频回归 | CI 与模拟器结果不代替真机全场景验收 |
| 签名与保留数据升级 | 最终签名 `1.3.1`（`versionCode 18`，沿用 `io.github.ts3mobile.app` 与公开证书 `e2391024…`）通过 16 KiB 对齐与 `libopus 1.6.1` 探针，并在 API 35 干净模拟器完成从公开 `1.3.0`（code 17）覆盖升级、保留 UID 与冷启动 | 最终签名包尚未完成真实身份、收藏和本地聊天历史的全量真机升级复验；证书与 APK 摘要以发布资产中的 `BUILDINFO.json` 与 `SHA256SUMS.txt` 为准 |
| 蓝牙、切网与浮窗真机 | 独立 QA 包（`io.github.ts3mobile.app.audioqa`）在小米 14（Android 16）上验证了标准蓝牙输出约 1 小时息屏收听（0 重连、`STALE=0`、`LATE=0`、`PLC=0.031%`）、Wi-Fi → 蜂窝切网原会话保留（0 重连）与慢起播无循环退役 | QA 包结果不代签最终正式签名包；最终正式包及非小米机型、Android 8–11 仍保留双向切网、蓝牙播放中断开防外放、浮窗长空闲／锁屏与系统遮挡等实机复验项 |
| 功能与构建边界 | 标准构建默认启用蓝牙标准音轨（`PERFORMANCE_MODE_NONE`）、8 秒蓝牙媒体句间保活、8 秒切网宽限与浮窗长空闲生命周期拆分 | 动态语音时间拉伸、固定 130 ms、蓝牙媒体 `VOICE_RECOGNITION`、弱网音频对照菜单、桌面 `.ini` 导入与本机录音实验室不包含在标准正式包中 |

详细数据与逐条放行条件见[1.3.1 验证记录与发版门禁](release/CANDIDATE_STATUS_2026-12-06.md)与[弱网音频对照记录](testing/AUDIO_COMPARISON_QA_2026-11-30_ZH.md)。

## 已知使用限制（1.3.1）

- **蓝牙安全静音与系统缓冲**：设备断开或蓝牙自动回退（含无回调回退）会立即触发收听安全静音，重连后需手动确认路由再恢复。Android / HAL 在回调到达前可能将已缓冲 PCM 送往扬声器，软件无法保证所有机型零瞬时外放。
- **厂商后台与划卡杀进程**：部分厂商 ROM 清理最近任务会跳过退出回调，请在应用或通知栏使用 **断开连接**；Android 通知权限、频道设置、勿扰与省电策略可能抑制提醒或限制长时后台。
- **语音与音频设备**：音量门控在安静时持续采集；设备回声消除（AEC）效果因机型与路由而异；默认蓝牙媒体模式下自动麦克风优先使用手机麦克风，也可在 **设置 → 输入与输出设备** 手动选择 LE Audio 耳机麦或传统 **蓝牙通话（使用耳机麦克风）**（传统通话模式音质可能下降，且 LE Audio 双工与传统 SCO 实机听感仍待不同机型与耳机验证，见 [ADR-0039](decisions/0039-media-friendly-voice.md)）。
- **切网保活边界**：短暂默认网络丢失时先保留原会话最多 8 秒并在已连接状态下容忍切网瞬间的瞬时 UDP 路由错误，待新网络就绪后探测原会话，但能否跨网络无缝续用仍取决于服务端与网络路径；无法维持时会走正常断线恢复。
- **文件、聊天与历史边界**：频道文件与同服聊天附件均为**只读下载**（单文件上限 20 MiB），不支持上传、自动下载或跨服取件；实时聊天仅存服务内存，可选本地聊天历史默认关闭（最近 7 天 / 500 条 / 512 KiB 限额，无云同步），且无已读回执。
- **身份与暂未提供能力**：`.ts3mbak` 身份备份不包含收藏与连接表单；标准正式包不含桌面 `.ini` 导入、Whisper、服务器管理、多服务器标签页或可选 APM 实验库。
- **协议依赖**：1.3.1 保持固定 `ts3mobile-1` 依赖（见 [ADR-0004](decisions/0004-take-ownership-of-ts3j-dependency.md)）；构建时如 JitPack 不可用，可按[贡献指南](../CONTRIBUTING.md)执行离线源码回退构建。

---

## English

[简体中文](#兼容性与验证范围--compatibility-and-validation) · [1.3.1 Release Notes](release/1.3.1/RELEASE_NOTES.md) · [Installation & Upgrades](INSTALLATION.md#english) · [Verification Status](release/CANDIDATE_STATUS_2026-12-06.md)

This page records platform requirements, protocol scope, verified coverage, and known limits for **TS3 Mobile 1.3.1 (versionCode 18)**. Unperformed physical-device checks are never reported as passes; exact release-gate status for the final signed artifact is tracked in [1.3.1 Verification Status](release/CANDIDATE_STATUS_2026-12-06.md) and the [Releases Index](release/README.md).

### Platform and protocol scope (1.3.1)

| Area | Scope and limits |
| --- | --- |
| Minimum Android version | Android 8.0 (API 26)+; Android 8/9 have not been physically accepted in this cycle |
| Primary test environments | Android 15 (API 35) emulators and Xiaomi 14 (Android 16 / API 36); single-device tests do not generalize to all OEM ROMs |
| Packaged ABIs & alignment | Universal APK with `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`; ZIP and 64-bit ELF LOAD segments are 16 KiB aligned (32-bit NDK `libc++` remains 4 KiB) |
| Server protocol | Full TeamSpeak 3 client protocol via pinned `ts3mobile-1` (`ts3j`); not ServerQuery, and no full TS5/TS6 compatibility claim |
| Voice codecs | Official Opus 1.6.1 (voice/music receive and voice send) and RNNoise; no legacy-codec or server-plugin guarantee |
| Active sessions | One active server session at a time; disconnect before switching servers |
| Languages | English and Simplified Chinese, selected from Android system/app locale (no in-app switcher) |

### 1.3.1 verification coverage and open gates

| Area | Verified evidence | Remaining limits |
| --- | --- | --- |
| Automated regressions | PR #33 (`327b8eb`) passed [GitHub Linux/x86_64 Android CI (#47733055296)](https://github.com/monet4070/ts3-mobile/actions/runs/47733055296) (ktlint, privacy scan, 1,111 JVM tests, TS3j fallback build, Lint, and full API 35 emulator suites); the 2026-12-05 boundary review also passed 45 audio emulator tests each on Android 11 & 15 | CI and emulator runs do not substitute for full physical-device coverage |
| Signing & upgrades | Final signed `1.3.1` (`versionCode 18`, keeping `io.github.ts3mobile.app` and public cert `e2391024…`) passed 16 KiB alignment and `libopus 1.6.1` codec probes, and upgraded in place from public `1.3.0` (code 17) on a clean API 35 emulator with UID preserved and cold launch verified | Full real-user-data migration of identities, bookmarks, and local chat history on physical devices remains to be rechecked; see `BUILDINFO.json` and `SHA256SUMS.txt` in release assets |
| Physical Bluetooth, handoff & floating PTT | Sideloaded QA build (`io.github.ts3mobile.app.audioqa`) on Xiaomi 14 (Android 16) verified ~1 hour screen-off standard Bluetooth listening (0 reconnects, `STALE=0`, `LATE=0`, `PLC=0.031%`), same-session Wi-Fi → cellular handoff survival (0 reconnects), and zero slow-start drain-thrashing | Sideloaded QA results do not sign off the final signed release APK; final-APK bidirectional handoff, in-playback Bluetooth safety mute, long-idle/lock floating PTT, and non-Xiaomi / Android 8–11 coverage remain open gates |
| Feature scope | Standard builds enable standard Bluetooth output (`PERFORMANCE_MODE_NONE`), 8-second Bluetooth media keep-alive, 8-second handoff grace, and split floating-PTT lifecycle by default | Dynamic speech time-scaling, fixed 130 ms, Bluetooth media `VOICE_RECOGNITION`, the audio comparison QA menu, desktop `.ini` import, and the local recorder lab are excluded from standard releases |

### Known limits (1.3.1)

- **Bluetooth safety mute & HAL buffering:** Headset removal or unexpected Bluetooth route fallback (including unnotified auto-route fallbacks) triggers a listening safety mute; confirm the route and unmute manually after reconnecting. Android/HAL may play already-buffered PCM on speaker before callbacks arrive, so zero transient speaker output cannot be guaranteed on every phone.
- **OEM task killers & background policies:** Swiping the app from Recents can kill the process before exit callbacks run—disconnect via the app or connection notification. Android notification permissions, channel settings, Do Not Disturb, and OEM battery policies can limit background sessions or alerts.
- **Voice & audio hardware:** Volume gate captures continuously during silence; real device AEC effectiveness varies by phone and route; in default Bluetooth media mode, automatic microphone prefers the phone mic, while **Settings → Input and output devices** allows manually choosing an LE Audio headset mic or explicit **Bluetooth call (use headset microphone)** (classic call mode may lower audio quality, and physical-device LE Audio duplex / SCO acoustics still require hardware verification; see [ADR-0039](decisions/0039-media-friendly-voice.md)).
- **Network handoff boundaries:** Brief default-network drops (up to 8 seconds) hold the original session, tolerate transient UDP routing errors while established, and probe the server once a usable network returns, but whether the server accepts continuation across path/IP changes still depends on server and network behavior; normal reconnect runs if continuation fails.
- **Files, chat & history boundaries:** Channel files and same-server chat attachments are **read-only downloads** (20 MiB per file; no uploads, automatic downloads, or cross-server retrieval). Live chat is memory-only with no read receipts; opt-in local chat history is off by default (7 days / 500 messages / 512 KiB limit, no cloud sync).
- **Identity & out-of-scope features:** `.ts3mbak` identity backups exclude bookmarks and connection forms. Desktop `.ini` import, Whisper, server administration, multi-server tabs, and the optional APM experiment are outside standard release builds.
- **Protocol dependency:** 1.3.1 keeps pinned `ts3mobile-1` ([ADR-0004](decisions/0004-take-ownership-of-ts3j-dependency.md)); if JitPack is unavailable when building from source, see [Contributing](../CONTRIBUTING.md) for the offline TS3j source fallback.

---

## 历史版本验收归档 / Historical Release Validation

- **1.3.0（code 17，2026-11-28）**：[中文发布说明](release/1.3.0/RELEASE_NOTES_ZH.md) · [English Release Notes](release/1.3.0/RELEASE_NOTES.md) · [验收状态](release/CANDIDATE_STATUS_2026-11-25.md)

- **1.2.0（code 16，2026-11-20）**：[中文发布说明](release/1.2.0/RELEASE_NOTES_ZH.md) · [English Release Notes](release/1.2.0/RELEASE_NOTES.md)
- **1.1.0（code 15，2026-11-09）**：[1.1.0 发布清单与验收](release/1.1.0/CHECKLIST.md) · [R4 候选验收](testing/IMPROVEMENT_R4_2026-11-07_ZH.md)
- **1.0.0（code 14 重发，2026-11-05）**：[重发记录](release/1.0.0/REISSUE_2026-11-05.md) · [1.0.0 发布清单](release/1.0.0/CHECKLIST.md) · [ADR-0021 稳定版发布决定](decisions/0021-stable-release-acceptance.md)
- **历史界面截图说明**：[文档截图索引](images/README.md)（仅展示界面，不扩大实机验收范围）
