# TS3 Mobile 1.5.0 用户体验与自维护 TS3j 复审

**第一批优先解决进房漏首句，同时验证切网误判和闭麦耗电。** 第一项已在离线夹具中确认事件顺序，可以直接改适配层。第二项有历史真机故障，当前版本仍缺双向声学验收。第三项在锁定版 TS3j 上复现了定时回调和停顿后的追赶，值得带着明确假设做 fork 对照包。原审的加密密钥缓存方案需要撤回。

**自维护 fork 的投入顺序。** 先评审已有互通证据的握手定宽修复，用现成时间戳补丁做语音对照，再验证按需发包。统计窗口和关闭日志时的开销适合单独修。进房次序、自动预览抢占、权限引导都可在移动端解决。

审查日期为 2026-12-12。对象为 `feat/1.5.0` 的工作树，HEAD 为 `189b3c0`，含当时未提交的 1.5.0 改动，`versionCode=20`。协议基线为项目锁定的 `com.github.monet4070:ts3j:ts3mobile-1`。下文区分本轮离线复现、能从当前实现确定的行为、旧版本设备记录，以及仍需采样的用户影响。[原性能审查](PERFORMANCE_AUDIT_1.5.0_2026-12-11_ZH.md) · [依赖归属决策](../decisions/0004-take-ownership-of-ts3j-dependency.md)

## 一、第一次进房，先让人听见队友

**离线夹具确认，可选资料查询延长了丢弃早期语音的窗口。** 当前建连顺序为握手、全频道订阅、查服务器组、查频道组、发布快照、发布 `CONNECTED`。两次组查询各有 1,500 ms 预算。离线夹具使用生产 `Ts3jSessionClient` 和假 socket，在组查询期间注入一帧，监听器实际顺序为 `CONNECTING → 订阅完成 → 开始查组 → 语音 → 查组返回 → CONNECTED`。服务的 `onVoiceFrame` 会在监听器尚未标记 connected 时计数并丢帧，同期文字和戳一戳也受 connected 判断约束。两次查询的预算说明慢服上可能损失多少等待时间，线上用户的平均等待仍待测。[建连顺序](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/Ts3jSessionClient.kt) · [组查询预算](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/Ts3jControlCommands.kt) · [服务接收条件](../../app/src/main/java/io/github/ts3mobile/app/service/ConnectionCoordinator.kt)

先保留现有订阅与拒绝处理。在现有就绪边界发布首份可用快照和连接状态，组名、徽标资料移到其后，由当前会话异步补齐。为组资料完成增加独立更新，即使之后没有成员进出，徽标也能显示。查询迟到、被拒或遇到用户正在发消息时，保持当前通话，优先让用户操作取得命令通道。断开、换服、切身份时撤销补全。验收用快服、两次慢应答和拒查组的 fake，各在查询中送入语音、文字、戳一戳，再切换会话。检查订阅完成后的接收顺序、已知静音与路由保护、当前频道可操作性以及旧会话回调隔离。

**从邀请到首句，还要把人的时间算进去。** Android 13+ 首次连接可能先等通知权限结果，允许或拒绝后都能继续。进房后还可能弹出一次可跳过的麦克风、后台和悬浮窗引导。对只想收听的人，这几次选择比布局快几十毫秒更值得验证。建议让“先收听”成为明确入口，首次发言才解释录音权限，启用浮窗或后台遇到限制时再给对应入口。保留通知受限时的退出途径。用新安装、邀请进入、拒绝录音三条路径记录点击数和“点加入至听见测试短句”的时间，并验证大字体和 TalkBack 下都能独立收听、开始发言、停止发言。[连接入口](../../app/src/main/java/io/github/ts3mobile/app/MainActivity.kt) · [首次权限引导](../../app/src/main/java/io/github/ts3mobile/app/ui/FirstConnectPermissionDialog.kt) · [PTT 按钮](../../app/src/main/java/io/github/ts3mobile/app/ui/MicrophonePanel.kt)

**地址解析和握手分别处理。** 当前入口通过 `InetAddress.getByName` 取一个地址，同次握手宽度重试复用该地址。双栈域名有多个结果且首选地址不可达时，当前路径没有逐地址回退。先给解析、握手和订阅分别计时。若此类失败占比可见，再对已有域名实行有总时限、可取消的顺序回退。保留显式端口，收到密码错误、封禁等明确拒绝立即结束，避免同一身份同时登录。另有已在正常互通中观察过的握手定宽编码问题，仓库已有独立候选、兼容性结果和回滚说明，值得优先纳入下次 fork 评审。地址回退用假解析器构造首址不可达、次址可达。编码候选沿用现有互通门禁。[建连实现](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/Ts3jSessionClient.kt) · [已有候选的验证范围](TS3J_WIDTH_CANDIDATE_2026-11-24_ZH.md)

## 二、大服里边说边用，找到真正挡住语音的那一步

**原审 P0-4 应扩大到快照的消费者。** 频道和成员事件先修改 store，只有当前 socket 已连接才尝试发布。因此“100 频道、200 成员”不能直接推出 300 次发布。一次实际发布会在协议会话锁内统计成员、复制频道、排序昵称，并复制服务器组、频道组及其图标的映射。随后服务在会话代际锁内更新快照、应用成员音量、同步聊天上下文和更新通知。语音投递也需要进入这把服务锁。大服事件可能让一句话变晚，即使当时用户只看聊天。先分别量发布次数、两处持锁时长、语音回调至入队耗时和 UI 帧时间。[事件发布条件](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/Ts3jEventAdapter.kt) · [快照构建](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/SessionSnapshotStore.kt) · [组映射](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/StateAwareTeamspeakClientSocket.kt) · [服务消费](../../app/src/main/java/io/github/ts3mobile/app/service/ConnectionCoordinator.kt)

先合并展示用发布，按组资料的修订复用只读映射。会话终止、自身移频、成员静音与身份变化仍按序立即生效，避免旧频道音频、文件或私聊目标越过切换边界。用同一批事件分别跑“小房间”“大服初次同步”“同步途中移频并有人讲话”，对比首份可操作快照时间、最终名单、成员音量生效时间及语音晚到数。服务已将说话人高亮按集合变化发布，并有 650 ms 保持期。持续说话的 50 帧/秒不能换算成整屏每秒重组 50 次。仅在帧时间或输入延迟显示问题时，再拆 UI 订阅和拖拽测量。[说话人集合](../../app/src/main/java/io/github/ts3mobile/app/service/SessionSpeakerActivity.kt) · [频道列表](../../app/src/main/java/io/github/ts3mobile/app/ui/ChannelPanel.kt)

**聊天刷图与手动操作会争用同一个文件传输槽。** 聊天缩略图、服务器头像/徽标各有自己的加载逻辑，底层同一会话的文件操作只有一个 busy 槽。图片卡进入组合后在会话作用域排队，滑走的卡片没有对应的排队撤销。默认自动预览可在蜂窝网运行，每张自动预览上限 4 MiB。连刷历史再点“上传”，可能同时遇到多余流量、排队和“忙”。单纯扩大 16 槽缓存解决不了这次手动操作。[图片请求入口](../../app/src/main/java/io/github/ts3mobile/app/ui/ChatInlineImageCard.kt) · [加载作业](../../app/src/main/java/io/github/ts3mobile/app/ui/ChatInlineImageScope.kt) · [会话传输互斥](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/Ts3jChannelFiles.kt) · [预览偏好](../../app/src/main/java/io/github/ts3mobile/app/settings/ChatImagePreviewPreferences.kt)

先在应用层取消已经离屏且尚未开始的自动任务，合并同一资源请求，让手动操作排在下一个可用槽位。保留已开始的用户上传和现有上传成功后只重发链接的语义。将“仅 Wi-Fi”按当前的非计费 Wi-Fi 条件执行，网络变化时复核自动任务。记录按用途区分的字节数和手动等待时间，再决定缓存大小。验收用图片长列表、慢传输、手动上传、切换计费网络与离开会话的组合。要求取消的排队任务发起零次下载、用户上传只提交一次、换服后没有旧图。同时观察持续通话的断续和内存峰值。[大小限制](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/ChannelFiles.kt) · [发图与重试语义](../../app/src/main/java/io/github/ts3mobile/app/ui/ChatImageSendSession.kt)

## 三、PTT、弱网和蓝牙，按丢字发生的位置优化

**上行先处理闭麦轮询和恢复时的密集回调。** 锁定 JAR 的 `HighPrecisionTimer` 使用 20 ms 周期，服务在连接时绑定带发送门限的麦克风源。本轮直接运行该类，参数与发布物一致。三轮各取最初 50 个间隔，空载回调频率均为 49.8 Hz。在一次回调内休眠 160 ms，实际间隔 163.5–165.1 ms，此后三轮均出现连续 7 个小于 10 ms 的间隔。这只测得桌面 JVM 的定时器行为。手机上是否造成语音突发还取决于当时有没有积压编码帧，实际电耗见下一节。[固定版本来源](../decisions/0004-take-ownership-of-ts3j-dependency.md) · [发送门限](../../app/src/main/java/io/github/ts3mobile/app/service/MicrophoneVoiceSource.kt) · [有限采集队列](../../audio-opus/src/main/java/io/github/ts3mobile/audio/opus/CaptureVoiceBuffer.kt)

fork 可先为移动端增加可选的“有帧或话段结束”唤醒方式，保留旧麦克风接口的轮询行为。静音等待、起讲唤醒、调度停顿后丢弃过期节拍分别处理。主动说话时的临时空队列与真正松开 PTT 有不同的结束语义。测试短按、连按、门控停顿、锁屏与断开同时发生。观察第一帧等待、结束标记次数和解除发送授权后的有效载荷。先证明对端能听清短词、松手后不会再传旧语音，再比较 CPU。[话段边界](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/TalkspurtMicrophone.kt) · [现有话段测试](../../ts3-protocol/src/test/kotlin/io/github/ts3mobile/protocol/TalkspurtMicrophoneTest.kt)

**下行先区分网络迟到、手机处理晚到和耳机起播慢。** TS3j 的 reader 和 handler 共用一个容量 65,536 的读队列。该容量并不说明正常通话已积压。普通包中 `VoiceFrame` 不带 UDP 到达时间，播放器在 `submit` 时才用 `nanoTime` 标记到达，协议内停顿可能表现成“网络抖动”。已有开发补丁可以测 UDP 接收到语音回调的耗时。把这一段与回调到播放入队、首写到播放头推进、对端实际听见的时间分别记录。只有前段排队反复超过一个语音帧且能解释听感时，再评估 fork 的语音分流。确认发送者、会话、普通语音/耳语顺序及结束标记都正确。[播放器打点](../../audio-opus/src/main/java/io/github/ts3mobile/audio/opus/OpusAudioPlayer.kt) · [协议时间戳及其边界](VOICE_TIMING_AND_ACTUAL_DEVICES_2026-11-23_ZH.md)

已有模拟器对照足以缩小选择范围。在一条突发抖动轨迹中，现行稳定档正常解码 209 帧、PLC 31 帧，实验动态档为 230/10。干净链路两者起播均为 90 ms，固定加深缓冲则为 130 ms。下一步用同一测试短句、同一对端和同一实际路由做听辨，分别测有线、蓝牙媒体、蓝牙通话。记录首字缺失、断续、伴随游戏或音乐时的音质，以及耳机摘下时是否意外外放。若网络与播放头正常而仅一种耳机起播慢，优先验证该路由的激活与反馈。维持实际路由确认和安全静音。[动态播放实验](DYNAMIC_SPEECH_PLAYOUT_2026-11-30_ZH.md) · [蓝牙配对方法](BLUETOOTH_OUTPUT_AB_2026-11-23_ZH.md) · [路由保护](../../audio-opus/src/main/java/io/github/ts3mobile/audio/opus/BluetoothPlaybackGuard.kt)

## 四、切网、锁屏和退出，以会话是否可用验收

**切网时，命令没有按时得到结果有多种原因。** 当前工作树给未明确阻止的断网保留 8 秒宽限，换网后的只读探测预算 5 秒。较早设备记录中的宽限为 2 秒。探测有独立工作槽，与其他命令共享提交锁并进入同一 socket 命令机制。服务器接受或明确拒绝都能证明往返。本地未提交和结果未知目前均归为 false，可能引发一次本可避免的重连。历史小米真机记录过切网后同身份仍在线的 521，尚无该候选最终签名包双向无缝恢复证据。[现行预算](../../app/src/main/java/io/github/ts3mobile/app/service/ConnectionLivenessPolicy.kt) · [探测结果映射](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/Ts3jClientSocket.kt) · [提交语义](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/BoundedSessionCommands.kt) · [历史真机记录](NETWORK_HANDOFF_2026-11-28_ZH.md)

先分别计数“没取得提交机会”“已提交未见应答”“收到服务器结果”“本地传输已关闭”。在原有总预算内给只读探测一次确定的提交机会，守住可靠命令的应答顺序。保留同身份拒绝的限定等待、无网暂停和用户主动取消。双向切网各做空闲及文件操作并行两组，分别记录①同一服务端客户端 ID 恢复双向语音，②新会话自动回到原频道并恢复双向语音，③需要手动干预。主指标为最后一句可听到下一句可听的间隔、成功次数/总次数及是否错回频道。另一个可独立验证的 fork 改动是将连接等待、保活截止时间从可被系统校时调整的时钟迁移到单调时钟，用可控时钟覆盖系统校时前后并保留既有超时预算。[锁定版连接等待与读循环](https://github.com/monet4070/ts3j/blob/db57d60c989e399626aa16d921390f5033e6cdeb/src/main/java/com/github/manevolent/ts3j/protocol/socket/client/AbstractTeamspeakClientSocket.java)

**锁屏耗电按三种负载测量。** 房间无人讲话、本人闭麦但队友持续说话、本人后台发言，分别涉及不同的 UDP、音轨和采集开销。当前可选 CPU 保活默认关闭，播放期间仍可按策略取得短租约。连接监视还会每秒检查本地传输状态。先固定手机、温度、网络与屏幕状态，每种负载做同机基线/候选/基线的 30 分钟对照。记录协议音频线程调度次数、进程 CPU 时间、CPU/Wi-Fi 锁持有时长、收发字节和电量计可用时的 mAh/h，并在挂机后突发一句测首句。定时器回调、内核唤醒和整机电量分别报告。若改善落在设备自然波动内，保留现行保活策略。[锁租约策略](../../app/src/main/java/io/github/ts3mobile/app/service/SessionPowerController.kt) · [Android 观察入口](../../app/src/main/java/io/github/ts3mobile/app/service/BackgroundRuntimeController.kt) · [连接监视](../../app/src/main/java/io/github/ts3mobile/app/service/ConnectionMonitor.kt)

**退出的使用成本会在下次进房时出现。** 当前显式退出有 2 秒总预算，区分本地清理和服务端确认自身离开。旧版小米记录显示，桌面清理可能先杀掉持有 socket 的进程。当应用仍能执行时，应用内断开和框架移除任务均取得过确认。保留一键断开入口，测“通知栏断开 → 立即用同一身份再进房”，记录退出确认、再进房成功、录音/音轨/锁释放。厂商杀进程另列为独立路径。fork 可在拥有准确原因时提供一次性终止回调，先与既有 watchdog 对读，再决定能否减少服务轮询。[有界退出](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/BoundedDisconnect.kt) · [清理与恢复](../../app/src/main/java/io/github/ts3mobile/app/service/SessionExitRunner.kt) · [设备历史](TASK_REMOVAL_DEVICE_2026-10-17.md)

## 五、原审其余项目怎样取舍

| 原审项目 | 本轮判断 | 进入开发的条件 |
| --- | --- | --- |
| P0-3 加密 | **撤回按 generation 复用最终密钥/已展开 AES 的建议。** 锁定 JAR 的 `computeParameters` 用 packetId 修正派生结果，修正后的数组传给 `KeyParameter`。同一代的不同序号使用不同的最终密钥。 | 先有真机双工热点。届时只评估不随包序号变化的中间结果。用基线逐字节比对不同方向、类型、序号回绕和重连，保留认证失败行为。95% 收益没有测量依据。 |
| P0-1、P1-8/9 统计、日志、接收分配 | 优先试关闭日志时跳过格式化，以及按时间从队首淘汰统计样本。每包扫描可由字节码确认，具体 Android 版本的分配量需实测。另发现 `getSentPacketsLastMinute()` 用的是 1 秒窗口。应独立修正并说明对库调用方的统计口径影响。 | 先测 1 人和 5 人语音的 CPU、分配和晚帧。用可控时钟覆盖秒/分钟边界、空闲后读数。收包缓冲复用须证明下游所有权已移交、下一包可接收完整长度。 |
| P1-11/12/13 JNI、编码复杂度、混音 | 本地四 ABI 的 RelWithDebInfo 编译记录显示 JNI 包装为 `-O2`，libopus 的 `opus_encoder.c` 已有末位 `-O3`。先查耗时落在包装、编解码还是采集处理。 | 中低端机持续发言测编码 p95、帧截止违约和温升。以相同码率盲听复杂度 10/6。复用 PCM 前验证多人混音、部分写、静音失效和下一帧不会覆盖待播数据。 |
| P0-5、P1-6/7、P2-15 图片、Compose、冷启动 | 先处理手动操作等待和快照竞争。按热点再做字节预算缓存、单图更新或启动 Profile。内置组徽标本地绘制，自定义图标才走加载路径。 | 记录进房可交互时间、滚动慢帧和重复下载字节。只有基线出现可复现的劣化才拆组件。按用户操作验收，允许必要的状态重组。 |
| P1-14 安装与更新 | 核对当前未签名 1.5.0 四 ABI APK 为 16,692,578 字节，其中四份 `libc++_shared.so` 在 ZIP 内占 4,672,964 字节。静态链接后部分代码会并入 JNI，净减少量须重打包。现行更新器按 BUILDINFO v1 的单一 `apkFile` 校验。 | 下载或安装确实是痛点时，先比较实际 APK 大小和覆盖升级。保持旧客户端能取得已签名、可校验的通用包。ABI 包的选择、摘要、签名、16 KiB 对齐与失败回退一起验证。 |

核对依据包括[固定 fork 的包变换实现](https://github.com/monet4070/ts3j/blob/db57d60c989e399626aa16d921390f5033e6cdeb/src/main/java/com/github/manevolent/ts3j/protocol/packet/transformation/PacketTransformation.java)、[统计实现](https://github.com/monet4070/ts3j/blob/db57d60c989e399626aa16d921390f5033e6cdeb/src/main/java/com/github/manevolent/ts3j/protocol/packet/statistics/PacketStatistics.java)、[JNI 构建](../../audio-opus/src/main/cpp/CMakeLists.txt)、[徽标显示](../../app/src/main/java/io/github/ts3mobile/app/ui/ParticipantGroupIcons.kt)和[更新清单解析](../../app/src/main/java/io/github/ts3mobile/app/updates/GitHubReleaseJson.kt)。

## 六、落地顺序与验证预算

| 顺序 | 交付范围与改动成本 | 继续或停止的依据 |
| --- | --- | --- |
| 先修首句，同步建立基线 | **小至中**。协议适配层移动可选组查询，服务层补就绪边界回归。用现有 QA 时间戳和诊断记录联通、首句、切网与锁屏基线。 | 慢组查询期间能收当前会话的第一句，拒查组也能聊天。订阅超时、真断线、跨会话回调仍满足现有约束。可单独合入和回退。 |
| 处理会打断任务的竞争 | **中**。适配层分别处理探测结果。应用层分别处理快照发布和图片优先级。每项单独在同一夹具与基线比较。 | 出现误判重连、手动上传被自动预览抢占、或快照持锁与晚帧相关时优先修对应项。同步复测稳定网络和小房间。 |
| 做一次小范围 fork 候选 | **中**。先独立评审现有握手定宽补丁。计时补丁用于 QA，发包调度和统计改动各自对照。 | 初始握手互通、首尾音节、弱网和退出均通过。选定改动使用新标签，复核锁、混淆 Release 与旧接口。可回退到 `ts3mobile-1`。 |
| 按实测热点投入 | **中至高**。读队列分流、密码学优化、播放算法、ABI 分发分别立项。 | 先证明该层对用户指标有可重复贡献，再改变默认值。若对端首句、可懂度、任务完成时间或能耗没有可分辨收益，到此停止。 |

**最小实机组合。** 一部常用机加一部中低端机，固定对端播放短词。从扬声器/有线基线开始，仅在蓝牙相关任务加入同一副耳机。进房和 PTT 每组先做 20 次，记录中位数、p95、丢首字次数/总数及最差样本。尾部差异接近测量误差时再扩样。切网两个方向各先做 5 次并回报每次结果。所有 A/B 使用同一构建类型、音量、频道负载和网络条件，变更一项，保留基线回跑。用离线数值、固定枚举和用户主动导出即可，诊断无需保存会话内容或端点。

**本轮验证。** 用 SHA-256 核对了缓存的锁定 JAR，使用 `javap -c -p` 复核定时器、包变换、统计与读队列。本轮运行了上述假 socket 顺序夹具和三轮离线计时实验，检查了 APK 清单、ZIP 条目与本地原生编译命令。使用 `./gradlew --offline :ts3-protocol:test --rerun :audio-opus:testDebugUnitTest --rerun :app:testDebugUnitTest --rerun` 重跑现有 JVM 用例，协议 234 通过、8 个需本地服务器的探针跳过，音频 365 通过，应用 710 通过，合计 **1,309 通过、8 跳过、0 失败**。本轮没有运行真机声学、功耗、蜂窝切换或签名升级实验。这些结果决定是否调整默认行为。仓库交付仅新增本篇复审。

**质量检查。** 使用仓库锁定摘要匹配的本地 Opus 源码包后，Gradle `quality`、音频 Debug Lint、应用 Debug/Release Lint 均通过。仓库隐私扫描有一个既有命中，位于 [LocalUploadProbeTest.kt](../../ts3-protocol/src/test/kotlin/io/github/ts3mobile/protocol/LocalUploadProbeTest.kt) 的回环地址字面量。本篇通过相同的端点文本检查。变更范围为文档 1 篇，生产代码、测试代码、配置各 0 项。
