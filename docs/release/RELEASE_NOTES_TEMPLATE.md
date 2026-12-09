# GitHub Release Notes Template (English-First Bilingual)

TS3 Mobile ships **one universal APK** that automatically follows the Android system language (`English` / `简体中文`). Do **not** split releases into separate language tags — doing so would break GitHub's `releases/latest` endpoint and the in-app **Check for updates** flow.

Instead, publish each GitHub Release body with **English first**, a **one-click top language jump link**, and invisible HTML comment markers (`<!-- lang:en -->` / `<!-- lang:zh -->`):

- **On GitHub Web:** HTML comments are invisible, English readers immediately see English highlights and APK download instructions, and Chinese readers can click `简体中文` at the top to jump straight to the Chinese section.
- **In the Android app (Check for updates):** `LocalizedReleaseNotes` parses `<!-- lang:en -->` and `<!-- lang:zh -->` so English phones only see English notes and Chinese phones only see Chinese notes, with an `English` / `简体中文` switcher inside the full notes reader.
- **Keep it scannable:** Aim for ~1,500–3,000 characters per language (the in-app parser allows up to 16,000 characters total) and link to `docs/release/<version>/RELEASE_NOTES.md` and `RELEASE_NOTES_ZH.md` for deep technical notes.
- **Avoid `<details>` / `<summary>` HTML tags:** The in-app Markdown renderer (Markwon) renders pure Markdown natively without HTML widgets.

---

## Copy-Paste GitHub Release Body Template

```markdown
[English](#english) · [简体中文](#简体中文)

<!-- lang:en -->
## English

> **One universal APK:** `ts3-mobile-<version>-release.apk` includes both English and Simplified Chinese UI automatically based on your Android system language.

**Version `<version>` (`versionCode <code_number>`) · Requires Android 8.0 (API 26)+**

### Highlights
- **Feature / Fix 1:** Concise user-facing summary.
- **Feature / Fix 2:** Concise user-facing summary.

### Upgrade & Verification
- Upgrade directly over existing official installs (`io.github.ts3mobile.app`) — do **not** uninstall first.
- Verify the APK against `SHA256SUMS.txt` and `BUILDINFO.json` attached below.
- Full notes: [English Release Notes](https://github.com/monet4070/ts3-mobile/blob/main/docs/release/<version>/RELEASE_NOTES.md) · [Changelog](https://github.com/monet4070/ts3-mobile/blob/main/CHANGELOG.md)

---

<!-- lang:zh -->
## 简体中文

> **单包双语：** `ts3-mobile-<version>-release.apk` 内置中英文界面，安装后自动跟随系统语言切换。

**版本 `<version>`（`versionCode <code_number>`）· 需要 Android 8.0 (API 26)+**

### 本次更新重点
- **功能 / 修复 1：** 面向用户的简明说明。
- **功能 / 修复 2：** 面向用户的简明说明。

### 升级与校验
- 官方正式包（`io.github.ts3mobile.app`）支持直接覆盖安装，**请勿先卸载**以免丢失本地身份与配置。
- 可使用下方附件中的 `SHA256SUMS.txt` 与 `BUILDINFO.json` 校验安装包。
- 完整说明：[中文更新说明](https://github.com/monet4070/ts3-mobile/blob/main/docs/release/<version>/RELEASE_NOTES_ZH.md) · [完整更新日志](https://github.com/monet4070/ts3-mobile/blob/main/CHANGELOG.md)
```
