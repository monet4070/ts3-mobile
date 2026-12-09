# TS3 Mobile 1.4.0 实施计划 / Release 1.4.0 Execution Plan

基线：`v1.3.1`（`versionCode 18`，commit `e3da205`）  
目标：`v1.4.0`（`versionCode 19`）  
主题：**设置信息架构重构 × 语音盲操与听感升级**

---

## 1. 范围与依赖顺序

| 阶段 | 工作包 | 目标与范围 | 涉及模块 | 新增 ADR / 边界约束 |
| :--- | :--- | :--- | :--- | :--- |
| **WP0** | 轻量解耦预备 | 抽取 `ParticipantAudioController`，将单人音量/静音状态更新与增益映射从 `TeamSpeakService.kt`（904 行）移出，保持公共 Binder 与世代门禁零变更 | `app/service/` | 仅内部解耦，不改变公共 API 与既有行为 |
| **WP1** | 设置信息架构与组件统一 | 总览重排为 4 大心智域（语音与音频 / 通知、身份与数据 / 通用与后台 / 帮助与支持），副标题统一实时状态摘要，尾部区分 `>` 与 `↗`；合并「收听与音频设备」并压缩重复状态卡为顶部可展开条；新增站内「通知与提醒」汇总页；解放「后台运行与电源」；合并「关于与更新」；分组「功能指南」；收敛单选控件为两套右侧指示规范，长边界说明改为 `ⓘ` 渐进披露 | `app/ui/` | **ADR-0043**；同步更新 `GuideRoute`、`GuideSpotlight` 与既有设置 UI 回归测试 |
| **WP2** | 单人音量与静音持久化 | 按稳定 UID 持久化单人音量（0–200%）与静音（跳过临时 `session:$id`）；有界 LRU（上限 200 人）、默认 100% 不落盘；在「收听与音频设备」与「本地数据」提供查看与一键重置；复用 1.3.1 损坏存档安全恢复策略 | `app/settings/`、`app/service/`、`app/ui/` | **ADR-0044**；与身份库物理隔离；日志零敏感字段 |
| **WP3** | 优先发言人自动闪避 | `ts3-protocol` 解析 `client_is_priority_speaker`；`audio-opus` 混音层在优先发言人活跃出声时对非优先成员施加平滑衰减（约 -10 dB）并在结束后平滑恢复；设置页提供总开关（默认开启） | `ts3-protocol`、`audio-opus`、`app` | `ts3-protocol` 保持纯 JVM；音频热路径零额外分配 |
| **WP4** | 轻量提示音（Earcons）与触觉反馈 | 新增「提示音与触觉」页：三档模式（精简提示音+触觉 / 仅触觉 / 关闭）+ 4 类独立事件开关（PTT 起止、蓝牙安全静音警告、断线/重连恢复、当前频道成员进出默认关），支持页内试听 | `audio-opus`、`app/service/`、`app/settings/`、`app/ui/` | **ADR-0045**；复用媒体通路不抢音频焦点；受蓝牙防外放安全静音强约束（触发安全静音或路由未确认时严禁外放声音，仅触发触觉） |
| **WP5** | 悬浮 PTT 手感增强 | 贴边自动吸附、横竖屏独立位置记忆、空闲半透明度（35%–100%）、展开态一键收听静音（Deafen）；权限区块对齐标准分组卡片；设置页实时预览 | `app/probe/`、`app/service/`、`app/ui/` | 严守 1.3.1 60 s / 5 min 采集上限、锁屏恢复与仅收听降级不变量 |

---

## 2. 明确延后项（Out of Scope）

- 硬件按键 PTT（前台音量键 / 线控 BLE Toggle）→ `1.5.0`
- 桌面 `.ini` 导入正式开放、身份安全等级离线提升、申请发言权、只读频道描述、Quick Settings Tile → `1.5.0`
- WebRTC APM 软件 AGC2 / 扬声器软 AEC、`ts3j` 空闲 20 ms 自旋治理、IzzyOnDroid / F-Droid 分发 → `1.6.0`
- Whisper、Server Chat、多语言扩展、TS6 协议观察 → `2.0` 候选

---

## 3. 质量与发布门禁

- `./gradlew quality :ts3-protocol:test :audio-opus:testDebugUnitTest :audio-opus:lintDebug :app:testDebugUnitTest :app:lintDebug :app:lintRelease :app:assembleDebug :app:assembleRelease`
- 独立回归测试覆盖：`ParticipantAudioController`、单人音量持久化/LRU/损坏恢复、`client_is_priority_speaker` 协议映射、Priority Speaker 平滑衰减、提示音与安全静音互斥、悬浮 PTT 偏好与一键静音、新版设置导航与引导锚点。
- 文档同步：`ARCHITECTURE.md`、`CHANGELOG.md`、`README.md` / `README_ZH.md`、`docs/decisions/0043–0045`。
