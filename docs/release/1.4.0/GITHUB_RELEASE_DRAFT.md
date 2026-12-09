[English](#english) · [简体中文](#简体中文)

<!-- lang:en -->
## English

> **One universal APK:** `ts3-mobile-1.4.0-release.apk` includes both English and Simplified Chinese UI automatically based on your Android system language.

**Version `1.4.0` (`versionCode 19`) · Requires Android 8.0 (API 26)+ · Compared with `1.3.1` (`versionCode 18`)**

### Highlights
- **Channel file & avatar uploads:** Upload channel files up to 20 MiB with live progress and overwrite confirmation. Open **My avatar** to crop, preview, upload, or clear your avatar.
- **Redesigned Settings & inline microphone workbench:** Streamlined Settings Overview with an attention banner, inline theme preview cards, and consolidated local data & updates cards. **Microphone settings** now includes an inline live local mic test (adjust gate, gain, and RNNoise in real time without a modal dialog), plus improved **Listening and output**, pinned **Floating PTT** preview, unified **Background and notifications**, direct-copy identity UID, and searchable **Feature help**.
- **Classic English voice cues, earcons & haptics:** Built-in offline desktop-style English voice announcements and crisp PTT mic clicks (or compact short tones), routed over media without stealing audio focus and strictly muted when Bluetooth safety mute or playback mute is active.
- **Per-user volume persistence & priority speaker ducking:** Remembers per-participant volume (0–200%) and mute overrides locally by stable TeamSpeak UID (encrypted, up to 200 entries) and smoothly ducks non-priority speakers (~10 dB) while a priority speaker talks.
- **Floating PTT ergonomics:** Optional edge snapping with independent portrait/landscape position memory, idle opacity slider (35%–100%), and an expanded one-tap listening mute button.
- **In-app verified updates, localized release notes & Star callout:** **Check for updates** can now download compatible official GitHub Release APKs directly inside the app with live progress, verify SHA-256 and signing certificates automatically, and launch Android's system installer (with browser fallback). Release notes automatically follow your device language (with an in-reader `English` / `简体中文` switcher for bilingual releases), alongside a quiet, local-only Star support callout.

### Upgrade & Verification
- Upgrade directly over existing official installs (`io.github.ts3mobile.app`) — do **not** uninstall first.
- Verify the APK against `SHA256SUMS.txt` and `BUILDINFO.json` attached below.
- Full details: [CHANGELOG.md](https://github.com/monet4070/ts3-mobile/blob/main/CHANGELOG.md) · [User Guide](https://github.com/monet4070/ts3-mobile/blob/main/docs/USER_GUIDE.md)

---

<!-- lang:zh -->
## 简体中文

> **单包双语：** `ts3-mobile-1.4.0-release.apk` 内置中英文界面，安装后自动跟随系统语言切换，无需区分语言包。

**版本 `1.4.0`（`versionCode 19`）· 需要 Android 8.0 (API 26)+ · 对比 `1.3.1`（`versionCode 18`）**

### 本次更新重点
- **频道文件上传与个人头像：** 支持上传 20 MiB 以内的频道文件，显示进度并在覆盖前确认；可从更多菜单进入「我的头像」，预览裁剪效果、上传或移除头像。
- **设置页易用性重构与页内实时试麦：** 总览页新增按需权限/保活预警条与原版微缩预览主题卡片一步切换；「麦克风设置」升级为页内实时本机试麦工作台（无需弹窗，实时拖动增益/门限/RNNoise 立即生效）；同时优化了「收听与输出」「浮窗 PTT」「后台保活与通知」「身份与备份」直出可复制 UID 及可搜索直达的「功能帮助」。
- **经典英文语音提示与触觉反馈：** 内置桌面端 TS3 风格离线英文女声播报与清脆 PTT 点击音（支持切换极简短音或仅触觉），复用媒体通路不抢焦点；蓝牙防外放安全静音或收听静音时严禁外放声音。
- **单人音量持久化与优先发言人闪避：** 按稳定 UID 本地加密记住单人音量（0–200%）与静音状态（最多 200 人，支持一键重置）；优先发言人讲话时自动平滑压低其他成员音量约 10 dB。
- **悬浮 PTT 手感增强：** 新增贴边吸附开关、横竖屏独立位置记忆、空闲半透明度滑块（35%–100%）及展开态一键收听静音按钮。
- **应用内更新直装、双语说明自动过滤与克制 Star 引导：** 应用内「检查更新」现支持直接从 GitHub Releases 下载兼容官方更新，实时显示进度并自动校验 SHA-256 与签名证书后调起系统安装器（同时保留浏览器下载兜底）；更新说明自动按系统语言展示（全文阅读页支持随时切换 `English` / `简体中文`），并在多次稳定使用后提供纯本地、零埋点的轻量开源 Star 引导。

### 升级与校验
- 官方正式包（`io.github.ts3mobile.app`）支持直接覆盖安装，**请勿先卸载**以免丢失本地身份与配置。
- 可使用下方附件中的 `SHA256SUMS.txt` 与 `BUILDINFO.json` 校验安装包。
- 完整说明：[更新日志 CHANGELOG.md](https://github.com/monet4070/ts3-mobile/blob/main/CHANGELOG.md) · [使用指南](https://github.com/monet4070/ts3-mobile/blob/main/docs/USER_GUIDE_ZH.md)
