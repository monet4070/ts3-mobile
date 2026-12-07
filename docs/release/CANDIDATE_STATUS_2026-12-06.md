# 1.3.1 验证记录与发布门禁 / Verification Record · 2026-12-06

目标版本：**TS3 Mobile 1.3.1（versionCode 18）**，基线为公开 [v1.3.0](https://github.com/monet4070/ts3-mobile/releases/tag/v1.3.0)（`versionCode 17`，标签 `f965c5f`）。本页区分**已完成自动化与独立 QA 包实机证据**和**最终正式签名包（`io.github.ts3mobile.app`）剩余发版门禁**；独立 QA 包与模拟器结果不代签最终正式工件。

Target release: **TS3 Mobile 1.3.1 (versionCode 18)** on top of public [v1.3.0](https://github.com/monet4070/ts3-mobile/releases/tag/v1.3.0) (`versionCode 17`). This record separates **completed automated and sideloaded QA device evidence** from **remaining release gates on the final signed APK (`io.github.ts3mobile.app`)**; QA sideload and emulator results never substitute for final signed artifact sign-off.

---

## 1.3.1 范围与构建决策 / Scope & Build Decisions

| 能力 / Area | 1.3.1 正式包行为 / Standard Release Behavior | 边界 / Limits |
| --- | --- | --- |
| 浮窗 PTT 生命周期 / Floating PTT lifecycle | 拆分显示意图、麦克风前台资格与有界采集；空闲收听不隐藏，保留 60 s / 5 min 采集上限，锁屏暂停／解锁恢复（超 10 min 降为仅收听），资格失效或真重连降级为「仅收听 · 点按恢复发话」 | 系统弹窗隐藏浮窗且无回调时，常开／门控仍可能持续至 5 min 上限；默认仍关闭自动显示 |
| 标准蓝牙播放 / Standard Bluetooth playback | 预期蓝牙输出默认启用 `PERFORMANCE_MODE_NONE`、160–240 ms 缓冲、40 ms 起播目标、8 s 媒体句间保活，以及慢起播 500 ms 首次出声宽限 | 有线／扬声器保持低延迟；单人 240 ms 接收预算不变；蓝牙断开防外放静音不变 |
| 切网保活 / Network handoff | 默认网络中断宽限由 2 s 增至 8 s；已连接状态下容忍瞬时 UDP 路由错误（`ENETUNREACH` / `EPERM` 等），网络恢复后探测原会话 | 能否跨源 IP 续用取决于服务端与网络路径；超 8 s、内核直接关闭 fd 或地址族不兼容时回退正常重连 |
| 后台电源与并发 / Power & concurrency | 语音播放期间按需续期 CPU 锁及 Android 10+ 低延迟 Wi-Fi 锁，句间保活／静默即释放；独立保活探测槽位、拒连提示与通知收尾加固 | Android 控制低延迟 Wi-Fi 锁实际生效条件；不能保证全部厂商 ROM 无限后台存活 |
| 本地存储恢复 / Corrupt archive recovery | 加密收藏／离线频道损坏时保留原文件并提供二次确认「清空本地数据」；非密钥偏好损坏日志记录后重置默认 | 与 TeamSpeak 身份完全隔离；不自动清除损坏的身份文件 |
| 排除的实验项 / Excluded QA experiments | 动态语音时间拉伸（`DYNAMIC`）、固定 130 ms（`FIXED_130`）、20 ms 预填（`PREFILL_20`）、蓝牙媒体 `VOICE_RECOGNITION` 录音源、弱网对照菜单、桌面 `.ini` 导入与本机录音实验室 | 全部保持关闭或仅 Debug / QA 构建可用，不进入正式包默认路径 |

---

## 已完成证据 / Completed Evidence

### 自动化与签名产物验证（2026-12-06 / 2026-12-07）

- **GitHub Actions Android CI**：PR #33 提交 `327b8eb` 通过 [Linux / x86_64 Android CI（#47733055296）](https://github.com/monet4070/ts3-mobile/actions/runs/47733055296)（24m18s），涵盖 ktlint、隐私扫描、三模块 JVM 单测、固定 TS3j 源码回退构建、Debug/Release Lint、发布构建以及 API 35 模拟器完整回归与探针。
- **正式签名 APK 与升级冒烟**：使用原公开沿用证书（`e2391024…`）签发 `ts3-mobile-1.3.1-release.apk`（`io.github.ts3mobile.app`，`versionCode 18`，四 ABI，非 debuggable），通过 `apksigner verify`、`zipalign -c -P 16 4`（16 KiB 对齐）以及 `tools/check-release-codec.py`（`libopus 1.6.1` 往返编解码通过）。在干净 API 35 模拟器上从公开 `1.3.0`（code 17）覆盖升级至最终签名 `1.3.1`（code 18），保留应用 UID（`appId=10210`）并冷启动成功。
- **既有模拟器专项回归（2026-12-05 边界与并发复审，见 [音频对照 QA 记录](../testing/AUDIO_COMPARISON_QA_2026-11-30_ZH.md)）**：Android 11 / 15 模拟器各通过 45 项音频回归；Android 11 应用专项 13 通过（1 项仅 API 31+ 跳过），Android 15 应用专项 54 通过。

### 小米 14 实机 QA 验证（独立 QA 包 `io.github.ts3mobile.app.audioqa`，非最终正式签名包）

设备：小米 14（Android 16 / API 36），测试日期：2026-12-06，隔离测试服务器（已脱敏，不记录地址、身份或昵称）：

1. **1 小时息屏蓝牙媒体收听（标准蓝牙输出，Session 8）**：总计约 58 分钟（含息屏 46 分 50 秒），0 次重连，息屏期间正常解码 148,745 帧，`STALE=0`、`LATE=0`、`PLC=46 (0.031%)`、`OUTPUT_UNDERRUNS=12`。
2. **慢起播修复与 Wi-Fi → 蜂窝切网验证（合入两项修复后的 `audioqa` 包，Session 9，289 s，标准蓝牙输出）**：
   - 切网窗口（539.5 ms 到达间隔）保持同一活动会话，**0 次重连**（仅 1 次 PLC、1 次欠载）。
   - 慢起播（`OUTPUT_START_SLOW_MS=86`、`BUDGET_RESETS=3`）仅创建 `OUTPUTS_CREATED=1`，**0 次 `OUTPUT_RETIRED(DRAINED)` 循环退役**。
3. **对照结论（用于决定 1.3.1 默认配置）**：
   - 标准蓝牙输出将蜂窝蓝牙欠载从旧低延迟基线的约 4.1–5.7 次／分钟降至非切网时段 0 次／分钟，确认为 1.3.1 默认启用。
   - 动态语音缓冲（`DYNAMIC`）在当前稳定优先档（`LATE=0`、`PLC=0.031%`）下无明显实听收益，决定继续仅限 Debug/QA，不合入 1.3.1 正式默认路径。
   - 音量门控在现有 A 包（`VOICE_COMMUNICATION`）+ 蓝牙媒体音乐并发场景下未出现明显压低前台媒体音量或降质，不引入 `VOICE_RECOGNITION` 录音源改动。

---

## 剩余发版门禁 / Remaining Release Gates

| 门禁 / Gate | 当前状态 / Status & Required Action |
| --- | --- |
| 最终源码提交与 GitHub CI | 已通过：PR #33（`327b8eb`）通过 [Android CI #47733055296](https://github.com/monet4070/ts3-mobile/actions/runs/47733055296)；后续合入仅含文档更新，已核验全部编译源码与构建配置输入不变。 |
| 正式签名 APK 与资产生成 | 已完成：`ts3-mobile-1.3.1-release.apk`（`io.github.ts3mobile.app`、`versionCode 18`、四 ABI、16 KiB 对齐、沿用公开证书 `e2391024…`、`libopus 1.6.1` 探针通过），并配套生成 `BUILDINFO.json` 与 `SHA256SUMS.txt`。 |
| 正式签名覆盖升级（`17 → 18`） | API 35 干净模拟器已完成从公开 `1.3.0`（code 17）到最终签名 `1.3.1`（code 18）的覆盖安装、UID 保留与冷启动验证；真实用户身份、收藏与本地聊天历史的全量真机覆盖升级留作发布后实机复验项。 |
| 最终包真机冒烟与多机型边界 | 在最终签名包上按需复验：双向 Wi-Fi ↔ 蜂窝切网（核对服务端客户端 ID，尤其关闭“始终开启移动数据”场景）、蓝牙播放中断开防外放静音、浮窗长空闲／锁屏恢复与系统遮挡，以及非小米机型和 Android 8–11 覆盖（未执行项继续在 [COMPATIBILITY.md](../COMPATIBILITY.md) 中如实标注）。 |

维护者确认以上门禁范围后即可发布 `v1.3.1`；任何未在最终签名包上执行的真机验证项均继续诚实标注为未覆盖风险，不以 QA 包或模拟器结果代签。
