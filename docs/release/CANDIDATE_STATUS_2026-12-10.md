# 1.4.0 验证记录与发布门禁 / Verification Record · 2026-12-10

目标版本：**TS3 Mobile 1.4.0（versionCode 19）**，基线为公开 [v1.3.1](https://github.com/monet4070/ts3-mobile/releases/tag/v1.3.1)（`versionCode 18`，commit `e3da205`）。本页区分**已完成自动化、本地 TeamSpeak 夹具与 Android 15 模拟器证据**和**最终正式签名包（`io.github.ts3mobile.app`）剩余发版门禁**；模拟器与调试签名结果不代签最终正式工件。

Target release: **TS3 Mobile 1.4.0 (versionCode 19)** on top of public [v1.3.1](https://github.com/monet4070/ts3-mobile/releases/tag/v1.3.1) (`versionCode 18`). This record separates **completed automated, local TeamSpeak fixture, and Android 15 emulator evidence** from **remaining release gates on the final signed APK (`io.github.ts3mobile.app`)**; emulator and debug-signed results never substitute for final signed artifact sign-off.

---

## 1.4.0 范围与构建决策 / Scope & Build Decisions

| 能力 / Area | 1.4.0 正式包行为 / Standard Release Behavior | 边界 / Limits |
| --- | --- | --- |
| 频道文件与头像上传 / Channel file & avatar uploads | 支持 20 MiB 以内频道文件上传、进度与覆盖确认（先写同目录临时文件、核对服务端字节数再切换原件；中断保留原件并清理残缺上传）；「我的头像」本地居中裁剪并重编码为 ≤180 KiB JPEG（去 EXIF）；选择器与活跃上传跨屏幕旋转恢复 | 受服务器权限与配额约束；移除头像展示后服务端可能仍保留副本；不支持自动下载或跨服取件 |
| 应用内校验更新直装 / In-app verified updates | 兼容官方更新可在应用内从 GitHub Releases 流式下载（15 分钟预算、可信重定向主机、立即取消断连）、校验 `BUILDINFO.json` SHA-256 与包名/`versionCode`/签名证书、按需申请未知来源权限后由私有广播接收器与进程级协调器调起系统 `PackageInstaller`；支持杀进程续装、取消复用缓存、`ENOSPC` 识别、浏览器兜底与升级后自动清理缓存 | 1.3.1 升级到 1.4.0 仍走浏览器下载；始终无后台轮询或静默安装；不兼容安装仍保持浏览器入口且绝不引导卸载 |
| 设置架构与效率升级 / Settings IA & workbench | 重构设置总览（按需预警条、状态徽章、内嵌外观微缩预览卡、统一「本地数据」与内嵌「关于与更新」）；「麦克风设置」升级为页内实时试麦工作台；「收听与输出」「浮窗 PTT」「后台保活与通知提醒」「身份与备份」「功能帮助搜索」「诊断折叠计数」全面改版 | 不含应用内语言切换；不新增启动强制引导 |
| 提示音、单人音量记忆、闪避与浮窗 / Sound cues, per-user audio, ducking & floating PTT | 内置离线 Apache-2.0 经典英文女声播报＋清脆 PTT 点击音与极简短音（媒体通路不抢焦点，静音／蓝牙安全静音／未确认路由严禁外放）；Keystore 加密记住最多 200 位稳定 UID 单人音量与静音；优先发言人约 -10 dB 平滑闪避（20/300/150 ms）；浮窗新增贴边吸附、横竖屏位置、空闲透明度与展开态一键静音 | 桌面 `.ini` 导入、Debug 本机录音实验室与弱网音频对照菜单继续排除在标准正式包外 |

---

## 已完成证据 / Completed Evidence

### 自动化与 GitHub CI 验证（2026-12-09 / 2026-12-10）

- **GitHub Actions Android CI**：PR #34 提交 `e3b0e5d` 通过 [Linux / x86_64 Android CI（#48360542667）](https://github.com/monet4070/ts3-mobile/actions/runs/48360542667)（23m01s），涵盖 ktlint、隐私扫描、Python 工具 34/34、Opus 48 组合兼容、身份备份向量、固定 TS3j 离线源码回退构建、三模块 JVM 1,235 项单测、Debug/Release Lint、发布构建、Release 身份与 `libopus 1.6.1` 探针，以及 API 35 模拟器 45 项音频测试与 408 项应用仪器测试全部通过。
- **Gradle 质量与构建**：`quality`（ktlint）、`:audio-opus:lintDebug`、`:app:lintDebug`、`:app:lintRelease`、`:app:compileDebugAndroidTestKotlin`、`:app:assembleDebug`、`:app:assembleRelease` 全部通过（Release APK 核对 `versionName = 1.4.0`、`versionCode = 19`、`minSdk = 26`、四 ABI 完整）。
- **JVM 单元测试**：三模块共 **1,235 项通过、7 项跳过、0 失败**（`ts3-protocol` 208 通过 / 7 跳过、`audio-opus` 365 通过、`app` 662 通过），覆盖覆盖上传回滚、非覆盖中断清理、单人音量写盘竞态、优先发言人闪避包络、提示音安全静音门禁、应用内下载并发取消与立即断连、缓存被回收后权限续装、双语发布说明过滤等全部新逻辑。
- **Python 工具与隐私扫描**：`tools/tests` **34/34 通过**（含按钮样式规则）；仓库 **1,236 个文件** 隐私扫描 **0 违规**。

### 本地 TeamSpeak 夹具与 Android 15 模拟器实测（2026-12-09）

- **TeamSpeak Server 3.13.7 本地夹具**：验证正常上传、完整覆盖、发送到 128 KiB 时中途取消后原文件逐字节完整保留、密码频道、权限拒绝与个人头像上传／移除往返。
- **API 35 模拟器仪器测试**：应用仪器测试 **401 项通过**、音频仪器测试 **45 项通过**、更新模块专项仪器测试 **34/34 通过**；验证频道文件与头像系统选择器在旋转后继续完成上传。
- **API 35 模拟器应用内更新全链路（同调试签名 `1.4.0 (19) → 测试包 (20)`）**：验证授权未知来源后强制杀进程重建仍自动复验缓存并续装、取消系统安装确认框不产生第二个 `UpdatesActivity` 且重试复用缓存、覆盖安装成功后 `cacheDir/updates/` 内的 APK 与 `pending-install.json` 均已自动清理。

---

## 剩余发版门禁 / Remaining Release Gates

| 门禁 / Gate | 当前状态 / Status & Required Action |
| --- | --- |
| GitHub Android CI | 已通过：PR #34（`e3b0e5d`）通过 [Android CI #48360542667](https://github.com/monet4070/ts3-mobile/actions/runs/48360542667)（23m01s）；后续合入仅含文档更新，已核验全部编译源码与构建配置输入不变。 |
| 正式签名 APK 与资产生成 | 需使用维护者持有的公开沿用正式签名证书（`e2391024…`）对 `app-release-unsigned.apk` 完成 16 KiB 对齐签名，生成 `ts3-mobile-1.4.0-release.apk`、`SHA256SUMS.txt` 与 `BUILDINFO.json`（含 `apksigner verify`、`zipalign -c -P 16 4` 与 `libopus 1.6.1` 探针核验）。 |
| 正式签名覆盖升级（`18 → 19`）与线上下载 | 使用最终签名 `1.4.0 (19)` 验证从官方 `1.3.1 (18)` 覆盖升级保留身份／收藏／本地聊天历史，并在发布后实测 GitHub Releases 实际下载与主流国产 ROM 安装器行为。 |
| 真机蓝牙路由与厂商后台保活 | 真机蓝牙音频路由、提示音防外放实听、国产 ROM 后台保活与 Android 8–11 覆盖继续在 [COMPATIBILITY.md](../COMPATIBILITY.md) 中如实标注，不以模拟器结果代签。 |
