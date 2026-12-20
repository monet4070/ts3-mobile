# 车载收听恢复安全验证

2026-12-20 · 本地独立补丁，工作树 `codex/playback-resume-safety`。从车载基点 `6a842a464dd8` 应用已评审的 C+ 页面后构建。没有改动 #38 的页面布局、触发方式、方向偏好或语音参数。

## 试用与回退

日常手机仅需安装 `TS3-Car-Safety-QA-debug.apk`。应用名为 TS3 Mobile Car QA，包名为 `io.github.ts3mobile.app.carqa`。与旧 C+ 试用包共用包名和本地签名，覆盖安装会替换旧试用版。它与日常应用、Voice QA、Car Voice QA 分开安装。旧车载包、组合包及独立语音包均不含此次修复。配套测试包只用于隔离模拟器。

在停车状态下进入车载页。安全静音后先选目标输出，再点确认恢复。确认期间若暂停提示仍在，请检查设备并重新选择。连接恢复、通知、快捷开关或浮窗均不能代替手动确认。普通静音仍可从快捷入口恢复。

| 文件 | SHA-256 |
| --- | --- |
| TS3-Car-Safety-QA-debug.apk | `1df84deed844d0d56e2f13f1c5710b6aa8c96a1526de4bd4a47d0290f57a01ab` |
| TS3-Car-Safety-QA-androidTest.apk | `488f40ee83f6eca053c30dfd28c4e46a3ca7361181a3c86ffc1a8a103c59ec6d` |

旧包只供离线回归比较。要停用此次试验，可退出并断开试用包，切回原应用。源码按下文的补丁顺序逆向撤回。没有新增存储字段或需要迁移的偏好。

## 可复现的问题和改动

1. 在旧路由器上，拔出已选输出后延迟设备通知，确认会解除静音。另一个用例让蓝牙重试被拒绝，观察者曾短暂收到解除静音状态。原有 26 项通过，新增两项均先失败。
2. 初版修复仅检查安全静音。增加普通静音与连续设备枚举失败用例后，32 项中仍有这两项失败。现在恢复前在路由锁内查询输出。列表有变化时刷新设备并拒绝本次动作，已移除选中输出时锁定静音。枚举抛错时保留静音并报告脱敏的异常类型。蓝牙重试在静音下完成。
3. Activity 传递渲染时看到的会话。服务验证连接、会话标识和静音状态，路由器验证同一份快照。已观察到切走又切回同一设备编号，也要求重新确认。设备无变化的重复通知保留快照。回调在路由锁内同步执行，不等待异步硬件事件。原有无参确认入口保留，新增的 `resumePlayback` 只接受路由器发布的快照。蓝牙实际出声仍由原有播放保护检查。
4. 通知、快捷开关与浮窗走普通静音路径。安全静音时快捷操作不会确认设备。快捷开关根据实际变化报告成功。无新增权限、构建开关、服务器依赖或发布配置。

## 验证范围

| 验证 | 结果 |
| --- | --- |
| Android 11 与 15 的 arm64 模拟器 | 两个系统各竖屏 33/33、横屏 33/33，共 132 次执行，无跳过。包含 25 项车载和密码弹窗、6 项通知、1 项服务和 1 项真实车载页。均未授予录音权限 |
| 安装与隔离 | 两台模拟器的应用及测试包哈希均与交付相符。其他已安装的 TS3 包 UID 与 APK 哈希前后一致。屏幕尺寸已恢复，只读模拟器已退出 |
| JVM | app 760 通过，audio-opus 373 通过，协议 279 通过、10 项需本地服务或专用夹具的探针跳过。合计 1,412 通过，无失败。协议结果复用 Gradle 缓存 |
| 构建与静态检查 | 首次 ktlint 提示缺空行，已修正。quality、Debug 两包、Release、两个模块 Debug 与 Release Lint 均通过。Lint 报告仍有警告，app 分别 98 和 97 条，audio-opus 各 2 条。仓库隐私检查和补丁空白检查通过 |
| Release 探针 | 两台模拟器的 Opus 1.6.1 回环、语音数据报均通过。API 30 链接器忽略一条 libc++ 未知条目警告。R8 构建仍有旧依赖规则及服务描述符警告 |
| 兼容检查 | 安全增量分别在主干、C+、语音 01–15 和车载语音组合树通过正反向应用。后两种只检查补丁兼容性，未据此重新打包或验证运行时行为 |

- **生产代码**　`MainActivity.kt`、`TeamSpeakService.kt`、`AudioDeviceRouter.kt`。仅处理静音、恢复及其快照校验。架构说明见 `ARCHITECTURE.md`。
- **独立测试**　从 `AudioDeviceRouterPolicyTest.kt` 提取共用的 `RouterTestPlatform.kt`。新增 `PlaybackResumeSafetyTest.kt` 六项和 `PlaybackResumeSessionTest.kt` 一项。后者通过真实离线服务验证普通快捷切换、安全静音时拒绝、缺失或不同的会话标识、合法恢复及麦克风状态。
- **车载专用测试**　单独的 `CarPlaybackResumeTest.kt` 从 MainActivity 菜单进入车载页，选择系统输出，取得已渲染的确认动作。在同一主线程回合内注入第二次路由丢失再执行旧动作，断言仍静音。再次选择并确认后恢复。仅模拟设备丢失信号，没有向扬声器播放测试语音。
- **配置**　复用 C+ 的本地 Debug 初始化脚本。正式构建及仓库配置未改。两份试用 APK 签名验证通过且证书一致。

## 如何复跑

评审包中的 `playback-resume-safety.patch` 可单独在主干基点 `5a7c811cb1bf` 应用。车载试用版在 `6a842a464dd8` 按下列顺序应用。只在干净的独立工作树执行。补丁验证脚本只读项目文件，使用临时 Git 索引，要求本地存在两个基点。

```sh
python3 "$KIT/verify-patches.py"
git apply "$KIT/car-cplus.patch"
git apply "$KIT/playback-resume-safety.patch"
git apply "$KIT/car-safety-test.patch"
./gradlew -I "$KIT/car-preview.init.gradle" quality :app:assembleDebug :app:assembleDebugAndroidTest \
  :app:testDebugUnitTest :audio-opus:testDebugUnitTest :ts3-protocol:test \
  :app:lintDebug :audio-opus:lintDebug :app:assembleRelease :app:lintRelease :audio-opus:lintRelease
adb -s "${QA_EMULATOR_SERIAL:?}" install -r -t app/build/outputs/apk/debug/app-debug.apk
adb -s "$QA_EMULATOR_SERIAL" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
python3 "$KIT/replay.py" "$QA_EMULATOR_SERIAL" build/car-safety-results
python3 tools/check-release-codec.py --device "$QA_EMULATOR_SERIAL" --check-voice
```

`KIT` 指向解压后的评审包。使用无录音权限、初始物理尺寸 1080×2340 的专用模拟器和新结果目录。脚本先运行竖屏，再临时指定 2160×1080，结束后复核尺寸恢复。通知测试可能授予该试用包通知权限。脚本没有授予麦克风权限。

## 仍需真机验证

请使用车载测试记录表的第 13–16 项。分别在蓝牙媒体、蓝牙通话和有线设备上验证连续收听中断开、重连、确认时拔出、确认后立即断开。额外测试普通静音时拔出，再从页面、通知或快捷开关尝试恢复。任何意外外放、自动恢复或发言均应中止试用并记录发生时序。

系统设备列表本身可能滞后，应用锁不能锁定物理插拔。未被系统观察到的断开重连、系统默认输出背后的硬件变化及真实蓝牙切换期间的声学结果仍待验证。此轮无实车、蜂窝、官方客户端听感、发热或电量结论。
