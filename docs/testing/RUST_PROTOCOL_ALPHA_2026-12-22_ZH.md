# Rust 协议核心 Alpha 互通验收

2026-12-22。范围为 Rust 四层协议栈与 Swift 6 绑定。Android 继续使用 TS3j。

## 弱网、乱序与长时间播放回归

本轮使用本地 UDP 模拟端、中继和 macOS 原生 libopus。修复前，中继重复转发第 4 个数据报时，Rust 连续交付了两次第 4 帧。仅重复首个 PONG 时，设置为 1.8 秒超时的测试连接在 5 秒内仍未断开。播放端则能把已补偿的迟到帧重新当作语音播放，还会用后到的 10 毫秒帧改变前一个丢失帧的补偿时长。

在仓库根目录运行以下命令。Swift 测试需要已同步的原生框架。

```sh
(
  cd rust
  cargo test --locked -p ts3-wire --test receive_history
  cargo test --locked -p ts3-session --test network --test voice_receive
  cargo test --locked -p ts3-session --test network accelerated_impaired_voice_soak -- --ignored
  ./scripts/build-ios-xcframework.sh
  ./scripts/check-ios-bindings.sh
  ./scripts/check-swift-runtime.sh
)
(cd ios && swift test --filter WeakNetwork)
```

| 场景 | 实测结果 |
| --- | --- |
| 传输层重复包与乱序 | 连接内最多保留 128 个完整数据报的随机化指纹，最后出现 2 秒后过期。合包副本只展开一次。使用相同外层包头但内容不同的明文包按到达顺序交付。Rust 与 Swift 均收到内层序号 `65535, 0, 1, 3, 2, 4`，最后一次为空标记。传输层计入 7 个有效数据报，读取失败为 0 |
| 旧 PONG | 只接受尚未确认的 PING 对应的 PONG。确认后同时移除更早发出的探测。重复首个 PONG 的连接按预期超时，乱序旧回复不会覆盖新 RTT |
| 发声期间短暂断流 | 中继丢弃连续 10 帧并更换上游 UDP 源端口。第 1 帧后直接收到第 12 至 16 帧和第 17 个结束包，随后在线探测和确认退出通过 |
| Rust 加速 UDP 回环 | 共发 131,072 帧，按每组 16 帧丢弃第 6 至 8 帧、重复第 4 和 16 帧、交换最后两帧。实际丢弃 24,576 帧，额外注入 16,384 个副本，乱序 8,192 对，跨过两次回绕。106,496 个保留帧及一个结束标记按预期交付，读取失败为 0 |
| Swift 播放 | 跨回绕乱序的四个音频帧与顺序解码的 PCM 逐一匹配。先到的结束标记会等待预缓冲窗口。已播放或已补偿的迟到帧不会重开话轮。无效 Opus 包不会推动序号或延长活跃期。缺少结束包时最多连续补偿 60 毫秒，空闲回收后允许复用发言者编号 |
| Swift 三小时虚拟时钟 | 独立播放测试采用固定 60 毫秒缓冲、20 毫秒合成静音和关闭带内纠错的真实 Opus 编解码器。540,000 个播放节拍跨 8 次回绕，去重 67,500 次，丢包补偿 101,250 次。每个预期播放节拍均输出 960 个样本，结束后缓存的编码字节数为 0 |

Rust 默认特性和全特性各通过 117 项。默认跳过的 7 项中，65,600 帧回绕、131,072 帧弱网回环及 Swift 回调已单独通过。其余 4 项依赖专用官方服务器，本轮未运行。Swift 包测试通过 31 项，iOS 设备和模拟器目标均完成类型检查、链接及无签名应用构建。加速回环和虚拟播放分别验证协议与音频层，不能据此推断三小时真机功耗、后台稳定性、听感或 Wi-Fi 与蜂窝跨 IP 切换效果。

## UDP 语音接收边界与故障隔离

旧版接收缓冲只能容纳 2,048 字节。回环测试复现了两种结果。加密合包被截断后认证失败，明文普通包则可能把截断的前缀交给音频层。修复后，握手和登录后的接收缓冲都多留一个字节用于识别超限数据报。只有登录后通过 QA-v6 完整结构检查的普通 Opus Voice 合包可以超过 2,048 字节。握手、控制、耳语和单包仍使用原上限。

最大合包按服务端包头、语音字段、段数、四个含 TOC 的段和可选尾字节计算，合计 `11 + 5 + 1 + 4 × 1,276 + 1 = 5,122` 字节。这个值是实现接受的上限。下面两种大包均为合成边界用例，现有 60 个 SDK 话轮中最大的数据报为 188 字节。

在 `rust/` 下运行以下检查。Swift 检查使用本机模拟端，需先生成同版绑定和框架。

```sh
cargo test --locked -p ts3-wire --test modern_login --test legacy_opus_bundles
cargo test --locked -p ts3-session --test voice_receive
cargo test --locked -p ts3-ffi --test voice_and_privacy
./scripts/build-ios-xcframework.sh
./scripts/check-ios-bindings.sh
./scripts/check-swift-runtime.sh
```

| 场景 | 核对内容 |
| --- | --- |
| 有效合包 | 明文、加密各发送 546 字节三段包和 5,122 字节四段包，最后发送一个结束标记。共 5 个数据报、14 段音频和 1 次空回调。逐段检查音频、尾字节移除和从 65534 开始的序号回绕 |
| 超限与截断 | 拒绝 2,049 字节的普通语音和耳语。5,123 和 8,203 字节的包即使前 5,122 字节可解析成四段，也不会产生音频回调。握手忽略超长 Step1 后能接受完整 Step1 |
| 故障分类 | 会话标记错、认证失败、五个长度错误和不支持的编码依次产生诊断码 `5, 1, 3, 3, 3, 3, 3, 4`。后续正常音频和结束标记均送达，在线探测成功 |
| 计数与隐私 | `voiceReadFailures` 只计传输层的 7 次失败。编码不支持的包在会话层被拒绝，和后续两个有效包一起计入 3 个已解析数据报。Rust 的协议、会话和 FFI 语音类型在调试输出中只保留编码、长度与耳语标志 |

Swift 回调签名不变。原先归入 `voice_malformed` 的会话标记错误和长度错误分别使用 `voice_session_marker_mismatch` 与 `voice_invalid_length`。调用方可沿用 `classifyVoiceReadFailure`。这轮未启动独立官方服务器。

本轮 Rust 默认特性和全特性各通过 110 项。每轮默认跳过的 6 项中，65,600 帧回绕和 macOS Swift 回环已单独通过，另 4 项依赖专用官方服务器。同步新版 XCFramework 后，macOS 的 23 项 Swift 测试通过。iOS 设备和模拟器目标均完成 Swift 6 类型检查、链接和应用无签名构建，未在设备或模拟器上运行。下文的 60 个话轮也已使用这版核心复跑。

## Issue #36 的 QA-v6 合包回归

Rust 与 Android 共用[合成输入](../../ts3-protocol/src/test/resources/fixtures/legacy-opus-bundles-wire.tsv)和[独立单段参考](../../ts3-protocol/src/test/resources/fixtures/legacy-opus-bundles-reference.tsv)。在 `rust/` 下执行以下命令。

```sh
cargo test --locked -p ts3-wire --test legacy_opus_bundles
cargo test --locked -p ts3-ffi --test voice_and_privacy legacy_bundle_reaches_ffi
./scripts/build-ios-xcframework.sh
./scripts/check-ios-bindings.sh
./scripts/check-swift-runtime.sh
```

明文与加密输入各 8 包，其中 5 个合包共 16 段，加上 3 个普通包，输出 19 段的序号与字节均匹配。覆盖标志、耳语、音乐、结束标记、可选尾字节、宽度边界、异常 TOC、单包回退和无效会话标记。加密回环在修复前将三段拼成一次回调，修复后 Rust 和 macOS Swift 均收到 65535、0、1 及序号 2 的结束标记。网络计数为 2。

另用[QA-v6 分话轮实验](ISSUE_36_LEGACY_OPUS_ZH.md)留存的 60 个合成话轮进行本地扩展回放。按原始标志、段数和正文重建数据报，经 Rust 解包后用项目的 macOS libopus 1.6.1 以 48 kHz 单声道解码。22 个含合包话轮使用对应的独立单段录入作参考，38 个普通话轮用原始载荷作对照。明文和加密两次各处理 6,307 个数据报，其中 465 个合包。每次还原的 7,110 段均与参考逐字节匹配，6,825,600 个 PCM 样本逐一相同。该回放只检查协议和解码，未测 iOS 播放缓冲、真机听感或商店版 Android 3.1.9。

## 环境与边界

从 [TeamSpeak 官方下载页](https://www.teamspeak.com/en/downloads/#server) 核对 macOS Server 3.13.9，压缩包 SHA-256 为 `b7a6f9016d019d239d29e3ba8c4a2f2b2eb93e3d6de94778aa35a30dbc768766`。获得本次许可确认后，使用全新临时目录、默认频道和无密码临时身份。只在 IPv4 回环监听语音和文件端口，关闭 ServerQuery。观察到官方进程另有出站 UDP 连接。启动输出可能含管理凭据，不归档、不提交。

探针只接受回环端口。语音使用与 JVM 文件探针相同的 20 ms 零 PCM 编码 Opus 帧。测试覆盖协议收发、身份和序列，未使用麦克风、扬声器或真实用户数据。

## 在独立服务端发现的问题

- 旧实现发送序号从 0 开始，现代登录超时。按随项目分发的 TS3j 客户端计数方式，先递增再取值。`clientek` 和 `clientinit` 分别使用 1 和 2，各包类型独立计数。服务器命令接收仍从 0 开始。
- 修复序号后，原来的版本、平台及版本签名组合收到拒绝码 525。恢复 TS3j 配套组合后登录成功。服务端可见平台标签为 `Windows`，不能用来判断运行设备。正式发布前须确认最终客户端版本资料。
- 没有 `return_code` 的订阅收到了传输 ACK，但没有成功终结应答，后续探测无法提交。现在会话命令分配单独的编号，过滤不匹配的应答和查询行。确认服务端会回显编号后，不再接受无编号的终结应答。保留无编号旧对端的单命令限制和超时后等待终结应答的规则。

## 复跑

在仓库的 `rust/` 目录运行。下列检查使用本地模拟端。Swift 命令需要 macOS、Xcode、Python 3 和两个 arm64 Apple 目标。

```sh
cargo test --locked --workspace --all-features
cargo test --locked -p ts3-session --test network accelerated_voice_rollover -- --ignored
./scripts/build-ios-xcframework.sh
./scripts/check-ios-bindings.sh
./scripts/check-swift-runtime.sh
```

独立服务端探针默认跳过。仅在已经接受许可并启动的专用空实例上顺序运行，端口示例可按本机配置调整。不要连接日常服务器。不同探针在同一默认频道并发会互相干扰。

```sh
export TS3_LOOPBACK_PORT=29987
TS3_SOAK_SECONDS=300 cargo test --locked -p ts3-session --test network local_server_duplex -- --ignored --nocapture
cargo test --locked -p ts3-session --test network local_server_handoff -- --ignored --nocapture
./scripts/check-swift-runtime.sh --duplex "$TS3_LOOPBACK_PORT"
```

`TS3_SOAK_SECONDS` 默认为 10，允许 1 到 3600 秒。双向探针每个节拍提交两帧，等待两端回调后再进入下一节拍。若本机调度延迟，实际耗时会增加。探针检查每帧的发送者、语音序号、编码、载荷和结束标记，超时或出现缺口即失败。弱网探针仅在指定序号允许丢失。

## 首轮独立服务端结果

以下官方实例数据采集于四个 crate 的第二批加固之前。后续调整了 ACK 校验、重传、回调和取消行为。下表的持续时间和帧数仅对应首轮版本。

| 检查 | 实测结果 |
| --- | --- |
| 官方 3.13.9 现代登录 | 两个独立 Rust 客户端完成握手、取得自身频道、完成只读探测，按 UID 定向的合成私聊在另一端核对成功，双方退出均有服务端确认 |
| 持续双向 Opus | 300.18 秒，每个方向 15,000 帧和一个结束标记，逐帧核对通过。增加开始及结束时的双端快照断言后，另跑 10 秒，每个方向 500 帧和一个结束标记通过 |
| 丢包、短时中断与端口迁移 | 首个登录命令和一次在线探测分别丢弃首发，观察到同序号重传。A 的前 100 帧每 10 帧丢 1 帧，B 准确收到其余 90 帧，反向完整。双向断流 650 ms 后更换上游 UDP 端口，旧路径只丢弃、不转发。原会话恢复后每端又收到 50 帧和结束标记，双方观察到的客户端 ID 和 UID 保持一致，未观察到离开再加入，随后私聊及确认退出通过 |
| 探测时间 | 3 秒、5 秒窗口都返回 `Unconfirmed`。14 秒观察窗口下两次分别用时 8.55 秒和 8.48 秒，后一次丢弃了 22 个走旧路径的数据报。时长从发起探测起算，包含断流。切换期间暂停提交语音，不能据此断言无缝切网 |
| 加速回绕 | 模拟端加密 UDP 回送 65,600 帧和一个结束标记，跨 65,535 → 0 后仍可探测及退出。另测保持在线超过自定义看门狗时限、断流后只报告传输关闭 |
| Swift 6 | macOS 宿主上跑通模拟端回送及官方实例双客户端收发，各方向 50 帧和结束标记，核对回调顺序与退出后拒绝发送。arm64 iOS 与模拟器目标均通过类型检查和链接 |

探针的 `TS3_HANDOFF_PROBE_MS` 默认为 14000，可在 1 到 14000 毫秒之间指定。设为 5000 可对照 Android 当前的探测预算。超出指定时间即失败，生产代码仍以调用方给出的超时为准。服务端响应时间可能受已有连接时长及排队数据报影响，这几次观测不足以确定固定阈值。

### 后续复跑受到的限制

连续多轮新建临时身份后，官方实例曾拒绝 Swift 连接，随后一次 Swift 双端复跑成功。最后一轮 Rust 两个独立服务端用例均在登录时收到 `3329`，先前的成功结果不能推导出连续重登稳定。初次持续运行的临时身份目标等级为 8，最终探针与 Android 默认值一致使用 10。两种等级均遇到过该拒绝。

根据本次服务端拒绝文本和 [官方错误码表](https://github.com/teamspeak/ts3client-pluginsdk/blob/master/include/teamspeak/public_errors_rare.h)，`3329` 为连接被封禁。此前 Rust 沿用了错误的身份等级映射。[身份校验失败码](https://github.com/teamspeak/ts3client-pluginsdk/blob/master/include/teamspeak/public_errors.h) 为 `519`，可能涉及身份无效或安全等级不足。现在 `3329` 返回不可重试的通用分类和固定封禁说明，保留原始数字，不暴露服务端自由文本。模拟端已分别验证 519、521 和 3329。触发本次封禁的具体条件没有确认。没有调整服务端策略，实例已停止，监听已释放，临时安装、数据库及日志已删除。

## 加固版复核

工作区已有的四套加固测试通过后，继续用模拟端复现以下边界。加固版使用本机模拟端，未重启官方实例。

- Rust 默认特性与全特性各通过 85 项，另有 4 项默认跳过。单独执行了其中的 65,600 帧回绕和 Swift 运行时用例。其余两项需要专用官方实例。
- 原审查包的 10 项测试全部通过。复跑脚本会追加 `base64` 测试依赖，因此只在临时副本中移除了已有的同名声明。测试脚本与测试源码保持原样。
- 重新构建 XCFramework 后，Swift 6 对 iOS 16 arm64 真机与模拟器目标均完成类型检查和链接。macOS 回环验证取消、50 帧语音、结束标记及确认退出。
- 格式、Cargo 类型检查、全目标全特性 Clippy 及仓库隐私扫描通过。按本地 RustSec 库扫描锁文件，未报告已知漏洞。UniFFI 绑定生成工具链的间接依赖 `basic-toml` 有一条停止维护警告。

| 场景 | 复核结论 |
| --- | --- |
| 传输确认与业务应答 | 首轮 3.13.9 观察到登录后带明文标记的 ACK。模拟端重现了业务应答已到、随后因 ACK 超时误断的情况。继续丢弃明文 ACK。会话命令收到经过认证、编号匹配且结果 ID 有效的终结应答后，停止对应命令的分片重传。只有旧编号应答和明文 ACK 时仍按超时断开。显式调用 `send_command_acked` 时，即使业务应答匹配也必须取得加密 ACK |
| 非法终结应答 | 编号正确、结果 ID 无效的应答曾导致调用提前返回 `Unknown`。会话与传输层现在共用同一解析规则，后续有效拒绝可正确返回 |
| 上传拒绝 | TCP 结束前和结束后 15 ms 的配额拒绝都返回失败，且不会发出删除正式路径的命令。干净 EOF 后的等待上限为 200 ms，受操作总预算限制。更晚的拒绝仍可能漏报。部分写入后的 TCP 失败可触发清理，仍有同名并发写入风险 |
| Swift 取消 | 只在 Rust 中中止任务无法让原生成的 Swift 代码传递取消。重新生成绑定后，macOS Swift 6 宿主在收到连接中回调后取消登录，观察到 `CancellationError`，等待超过模拟端握手延迟后仍离线。可取消范围为九个 `async throws` 方法，实际运行时取消用例覆盖 `connect` |
| 客户端释放 | `close()` 关闭派发器，后续登录明确失败。需要复用同一监听器时使用 `disconnectBounded()`。回环测试连续两次登录、确认断开通过 |

加固版修改不改变 Android 协议栈。Swift 绑定和 XCFramework 需要用同一版构建脚本重新生成。构建会检查 UniFFI 0.33 生成模板，模板变化时停止，避免新版本悄悄丢失取消语义。

## 第三轮应用集成前加固、模块拆分与官方 3.13.9 复测

面向 iOS/iPadOS SwiftUI 正式集成、`3329` 封禁归因与可维护性拆分，完成第三轮生产修复、大文件拆分与最新代码在独立官方 TS3 3.13.9 实例上的全流程复测：

- **模块拆分与异步栈安全**：将 `ts3-session/src/models.rs`（722 行）、`ts3-ffi/src/types.rs`（1,133 行）与 `ts3-ffi/src/client.rs`（807 行）按领域拆分为单文件均小于 300 行的子模块，并保持公开 Rust API 与 UniFFI Swift 签名完全兼容。拆分回归期间排查出 `files_stream.rs`、`files.rs`、`transport.rs`、`handshake.rs` 中位于异步状态机栈上的大型字节数组会在嵌套 `async` 包装下导致线程栈溢出（在 iOS 512 KiB 后台线程上尤为危险），已全部改为堆分配缓冲。
- **本机自动化验证**：Rust 默认特性与全特性各通过 95 项测试（另有 6 项默认跳过，含 4 项独立官方服探针、1 项加速回绕与 1 项 Swift 运行时用例）；65,600 帧加速回绕与 macOS Swift 6 运行时验证（登录取消、在途非抛错命令 `sendTextMessage` 取消、异步身份生成、同步状态/诊断指标、回送及确认退出）全部通过；arm64 iOS 16 真机与模拟器目标完成 Swift 6 类型检查和链接；`cargo fmt --all --check`、`cargo check --locked --workspace --all-targets --all-features`、`cargo clippy --locked --workspace --all-targets --all-features -- -D warnings` 及仓库隐私扫描全部通过，`Cargo.lock` 保持锁定未漂移。

| 修复项 | 复核结论 |
| --- | --- |
| `3329` 封禁与 `524` 限流实测归因 | 会话握手现按当前身份 UID 派生独立 `hwid`（与 Android 一致），`ConnectionStatus` 暴露 `server_error_code`、`retry_after_seconds` 与细化类别（`Banned`、`InvalidPassword`、`ServerFull`、`InvalidNickname`、`VersionRejected`），仍脱敏不透传服务端自由文本。在全新官方 3.13.9 实例上实测证实：短窗口同源 IP 连续快速登录（约 3–4 次）会触发服务端反洪泛拒绝 `3329`（`msg="connection failed, you are banned"`、`extra_msg="flood prevention, please try again later"`，不附带 `bantime` 倒计时），单客户端短时高频命令则触发 `524`（client flooding）。客户端现准确归类为不可自动重试的 `Banned` + `server_error_code=3329` + 脱敏摘要 |
| 官方 3.13.9 线协议 ACK 实测 | 通过回环透明头审计代理抓测官方 3.13.9：握手阶段收到 2 个加密 ACK，登录后全部 11 个服务端 ACK 均携带 `UNENCRYPTED` 标志和非零 8 字节 MAC。因会话命令统一校验 EAX 认证且编号匹配的终结应答，`disconnectBounded` 在完整退出预算内等待确认离开，实测全流程命令重传 `0` 次、`disconnectBounded` 耗时 `1 ms` 且无 `command_ack_timeout` |
| Swift 全量异步取消 | 取消适配器动态覆盖全部 13 个 `async throws`（含顶层异步身份生成与 PoW 提级）与 15 个可取消非抛错 `async` 接口（返回安全 `Unknown` / `Unconfirmed` / `false` / 空快照，避免 `try!` 崩溃），仅保留 `close` 与 `disconnectBounded` 不可中断 |
| iOS 集成能力补齐 | 新增 RFC 8305 风格 IPv6/IPv4 交错建连（遇到服务端明确拒绝立即中止其余候选）、按 `(channel, path)` 隔离且可自动恢复的目录列表排空、管理/戳人操作 `expected_uid` 校验、`CallbackDispatcher` 快照合并与关键状态防淘汰、非阻塞诊断指标、常驻内存流式文件上传/下载（含进度回调与原子替换），以及上传干净 EOF 后 400 ms 延迟拒绝宽限 |

### 第三轮官方 3.13.9 独立实例实测结果

在全新洁净临时目录重新核对官方 3.13.9 压缩包 SHA-256 并以仅 IPv4 回环语音/文件端口、关闭 ServerQuery 启动后，按以下 5 项顺序执行（复测结束后已停止进程、确认端口释放并删除临时安装、数据库及日志）：

| 官方 3.13.9 实测项 | 实测结果 |
| --- | --- |
| 协议、诊断、TCP 文件与权限审计（`local_server_round3_audit`） | Keepalive 后 `transport_diagnostics()` 测得 `rtt_ms=0`、`command_retransmits=0`、`remote_is_ipv6=false`；`channel_info`、`client_info`、`update_presence` 通过；`poke_client_checked` 校验 UID 失配本地拦截、匹配则双端送达；真实 TCP 文件端口完成头像上传（`upload_own_avatar`）、对端下载校验（`download_server_image` 逐字节与 MD5 一致）与清除（`clear_own_avatar`）；`list_channel_files` 返回空目录，默认访客上传按权限准确返回 `PermissionDenied`；临时频道创建、加入、`update_talk_power_request` 与带 `expected_uid` 校验的 `set_client_talker`、`move_client` 防误操作及 `kick_client` 全部通过；`disconnectBounded` 确认耗时 `1 ms` |
| 60 秒持续双向 Opus 压测（`local_server_duplex`） | 60.02 秒，每个方向 3,000 帧及 1 个结束标记逐帧核对通过，零缺口、零解码失败，双端快照与私聊及确认退出通过 |
| 丢包、短时中断与 UDP 端口迁移（`local_server_handoff`） | 登录与探测首发丢包重传、前 100 帧每 10 帧丢 1 帧、650 ms 双向断流后切换上游 UDP 端口，`ServerReplied` 在 8.46 秒恢复并丢弃 21 个旧路径数据报，随后每端 50 帧语音、私聊与确认退出通过 |
| Swift 6 真服双端双向语音（`check-swift-runtime.sh --duplex`） | macOS Swift 6 双客户端现代登录、双向 50 帧 Opus 及结束标记、回调顺序与服务端确认退出全部通过 |
| 受控 `3329` 反洪泛封禁探针（`local_server_flood_ban_probe`） | 连续无间隔快速建连在第 3 次触发官方 `3329` 反洪泛拒绝，核实原始字段为 `error_id=3329`、`extra_msg="flood prevention, please try again later"`，且客户端结构化分类与脱敏摘要完全符合预期 |

复跑新增官方服探针命令（与上文独立服务端探针一样，仅在专用空实例上顺序执行，各套件之间需保留数秒间隔以避免触发官方服短窗口 IP 反洪泛）：

```sh
export TS3_LOOPBACK_PORT=29987
cargo test --locked -p ts3-session --test server_retest local_server_round3_audit -- --ignored --nocapture
cargo test --locked -p ts3-session --test server_retest local_server_flood_ban_probe -- --ignored --nocapture
```

## 尚未验证

- 本机无已安装的 iOS 模拟器运行时，配对设备不可用。Swift 实际执行仅覆盖 macOS。
- 同地址更换 UDP 源端口不能覆盖 Wi-Fi 与蜂窝跨 IP 切换。仍须在设备上验证双向切换、休眠唤醒和多小时持续音频，包括真实采集、播放、抖动和听感。
- 官方 3.13.9 实测已覆盖真实 TCP 头像上传/下载/删除与频道目录列举，但默认访客账号无频道文件上传/重命名权限，高权限下的官方服频道文件安全覆盖替换与多用户并发写入仍未在真服实测。
- 没有测试其他 TS3 版本、TS5、TS6。继续保留内部 Alpha 定位。
