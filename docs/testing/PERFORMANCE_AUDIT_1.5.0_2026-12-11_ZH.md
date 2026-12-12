# TS3 Mobile 全链路性能与续航深度审查报告（1.5.0 基线，2026-12-12 复审修订版）

- **初审日期**：2026-12-11
- **复审修订日期**：2026-12-12（结合 [1.5.0 用户体验与自维护 TS3j 复审](USER_EXPERIENCE_AUDIT_1.5.0_2026-12-12_ZH.md) 完成逐项核实、纠偏与优先级重排）
- **基线版本**：`1.5.0`（`versionCode = 20`，`feat/1.5.0` 工作树）
- **自维护协议栈**：`com.github.monet4070:ts3j:ts3mobile-1`
- **审查方式**：代码静态审计 + `ts3j-ts3mobile-1.jar` 字节码反编译核查（`javap -c -p`）+ 离线夹具顺序复现 + Release APK 包体实测。
- **落地与真机验收记录**：第一至第三阶段客户端侧改动（`P0-0`、`P0-4`、`P0-5` 含单 key 图片刷新与图标/头像分桶 LRU、`P1-16` 客户端侧、首次连接“先收听”引导、按需发送桥接）与 `ts3j` 组合候选（`0002–0007` / `ts3mobile-2-candidate`）均已完成落地与真机实测，详见 [PERFORMANCE_VERIFICATION_2026-12-12_ZH.md](PERFORMANCE_VERIFICATION_2026-12-12_ZH.md)。

> [!IMPORTANT]
> **2026-12-12 复审关键修订说明**
> 1. **撤回原 `P0-3`（按 `generation` 缓存最终 AES 密钥 / 展开 `AESEngine`）**：核查 `PacketTransformation.computeParameters` 字节码偏移 `131–171` 后确认，SHA-256 派生输出还会与每包不同的 `packetId` 高/低两字节异或后再传入 `KeyParameter`，因此同一代内不同包使用**不同的最终密钥**；原文“前置开销降低 95%+”无实测依据，一并撤回。
> 2. **新增 3 项高影响真实体感瓶颈**：建连期串行 `requestGroupLists()` 导致“进房漏首句 / 漏早期聊天与戳一戳”（`P0-0`）、服务层 `onSnapshotChanged` 与 `onVoiceFrame` 争用同一把 `sessionGeneration` 锁（合并入 `P0-4`）、聊天自动预览滑离不取消并与手动上传争用 `Ts3jChannelFiles` 唯一 busy 槽（合并入 `P0-5`），以及切网探测结果映射不清与 `ts3j` 墙钟/统计窗口 Bug（`P1-16`）。
> 3. **修正对 UI、JNI 与 APK 收益的高估**：`SessionSpeakerActivity` 已有集合去重与 650 ms 保持期；内置角色徽标为本地矢量绘制；`libopus` 的 `opus_encoder.c` 在 RelWithDebInfo 下已启用 `-O3`；改 `c++_static` 与拆 ABI 包需计入静态并入增量及 `BUILDINFO v1` 单文件更新器兼容性。所有未实测项均改为**“先建立真机基线，确认热点后再动默认值”**。

---

## 一、修订后核心结论一览

按“**真实用户体感影响 × 已验证确定性 × 改动风险**”重新排序：

| 编号 | 优先级 | 所属模块 | 瓶颈与结论摘要 | 验证状态 | 进入开发条件 / 收益评估 |
| :--- | :---: | :--- | :--- | :--- | :--- |
| **P0-0** | P0（新增） | `ts3-protocol` | 建连期在 `CONNECTED` 前串行阻塞查询服务器组与频道组（各 1,500 ms 预算，合计最高 3 s），期间早期语音/文字/戳一戳被服务丢弃 | **离线夹具已复现** | **确定性高收益**：改为 `CONNECTED` 后异步补齐组资料，可立减慢服进房等待并消除漏首句（1.5.0 新引入退化） |
| **P0-4** | P0（扩展） | `ts3-protocol` + `app` | 大服突发事件触发多次全量快照构建（统计、复制、昵称排序、组映射复制）；且消费端 `onSnapshotChanged`（含 `updateNotification()`）与 `onVoiceFrame` 共用同一把 `sessionGeneration` 锁 | **源码确认** | **高收益**：合并展示发布、把非原子重活移出代际锁，保护大服下的实时语音投递与进房流畅度 |
| **P0-5** | P0（扩展） | `app` + `ts3-protocol` | 聊天自动预览卡片滑离不取消排队，默认蜂窝可下 4 MiB，且与手动发图/看大图争用唯一 `Ts3jChannelFiles` busy 槽；同时 `ServerImagePreviewCache` 仅 16 槽（针对自定义图标与头像） | **源码确认** | **中高收益**：优先实现离屏取消排队 + 手动操作抢占优先 + 仅非计费 Wi-Fi 复核；再按实测决定自定义图标/头像分桶 LRU 大小 |
| **P0-2** | P0 | `ts3j` | `HighPrecisionTimer`（`TS3J AudioThread`）闭麦挂机仍以 ~49.8 Hz 持续唤醒，且含尾部自旋与漂移钳位符号 Bug（160 ms 停顿后实测出现连续 7 次 `<10 ms` 追赶） | **锁定 JAR 离线实测复现** | **中至高（需真机 30 分钟 A/B 测功耗）**：先在 fork 中增加按需事件唤醒并严格验证短词起讲与松手止音，再比对 CPU 与电量 |
| **P0-1** | P0→P1 | `ts3j` | `PacketStatistics` 每包对 60 s `ArrayList` 执行 `removeIf` 扫描与 `BitSet` 分配；另发现 `getSentPacketsLastMinute()` 误用 1 秒窗口 | **字节码确认** | **中等收益**：先测 1 人/5 人语音的 CPU 与分配占比，再改为队首淘汰或环形桶并单列修正 1 分钟窗口口径 |
| **P1-16** | P1（新增） | `ts3-protocol` + `ts3j` | 切网只读探测 `probeLiveness` 将未提交/未知与真失联均映射为 `false`，易引发误重连与 521 冲突；`AbstractTeamspeakClientSocket` 连接等待/保活依赖可变系统墙钟 | **源码与历史真机记录确认** | **高口碑收益**：细化探测状态并给只读探测确定提交机会，双向切网实机验收；fork 迁移至单调时钟防 NTP 校时干扰 |
| **P1-8** | P1 | `ts3j` | `Ts3Debugging.debug(...)` 关闭时仍每包无条件拼接字符串与 `InetSocketAddress.toString()` | **字节码确认** | **低风险小收益**：补齐 `if (Ts3Debugging.isEnabled())` 守卫，零风险消除热路径无效字符串分配 |
| **P1-9** | P1 | `ts3j` | UDP 收包每包新建 `byte[500]` 与 `DatagramPacket` 并重复 `setSoTimeout` | **字节码确认** | 需先确认下游缓冲所有权移交安全后再复用接收缓冲与去重 `setSoTimeout` |
| **P1-10** | P1 | `ts3j` | `VOICE` / `VOICE_WHISPER` 与大 `COMMAND` 共用容量 65,536 的单一 `readQueue` | **字节码确认** | **先测量再决定**：用现成时间戳补丁分离“UDP 到达→语音回调”耗时，确认排队反复超过 1 帧（20 ms）时再评估分流 |
| **P1-6 / P1-7** | P1→P2 | `app` (UI) | `MainActivity` 顶层收集 `TeamSpeakServiceState`；`ChannelParticipantRow` 传大对象与常驻动画/`onGloballyPositioned`。**纠偏**：`SessionSpeakerActivity` 已按集合变化 + 650 ms 防抖，非 50 Hz 触发 | **源码确认** | **热点驱动**：先测量大服滚动帧时间与输入延迟，仅在出现可复现慢帧时拆局部 `StateFlow` 与收窄行入参 |
| **P1-11/12/13** | P1→P2 | `audio-opus` | JNI `nativeDecode`/`nativeEncode` 每帧 `std::vector` + 新建 Java 数组；Opus 编码 `COMPLEXITY(10)`；`ParticipantGainMixer` 每帧临时集合/数组。**纠偏**：`libopus` `opus_encoder.c` 已有 `-O3`，JNI 包装为 `-O2` | **源码与编译命令确认** | **热点驱动**：先在中低端机测编码 p95、帧违约与温升；复杂度 `10 vs 6` 需同码率盲听，复用 PCM 需确保不覆盖待播数据 |
| **P1-14** | P1→P2 | `app` / 构建 | 未签名 1.5.0 四 ABI APK 为 16,692,578 B，其中四份 `libc++_shared.so` 在 ZIP 内占 4,672,964 B。**纠偏**：静态链接后部分运行时会并入 JNI，净减量小于 4.7 MB；且现行更新器按 `BUILDINFO v1` 单 `apkFile` 校验 | **APK 实测确认** | 仅当包体成为实际分发痛点时推进，需重打包测净体积并兼容旧客户端更新校验 |
| **P2-15** | P2 | `app` | 缺少 Baseline Profile；`ChatInlineImageScope` 全局 `cacheVersion++` 触发所有图片气泡重组；首次连接权限引导可增加“先收听”降摩擦 | **源码确认** | 优先把“先收听”纳入体验优化；Baseline Profile 与单 key 刷新按冷启动/滚动采样决定 |
| **~~P0-3~~** | **已撤回** | `ts3j` | ~~按 `generation` 缓存最终 AES 密钥 / 展开 `AESEngine`~~ | **字节码反证撤回** | `computeParameters` 会用 `packetId` 异或修改 `key[0..1]`，不可跨包复用最终密钥。无真机双工热点前不碰密码学代码；若未来确有热点，也仅能评估异或前的 SHA-256 中间态并逐字节回归校验 |

---

## 二、重点问题技术证据与改造边界

### 1. [P0-0] 建连期可选组查询延长“进房漏首句”窗口（1.5.0 新引入）
- **证据位置**：
  - [Ts3jSessionClient.kt](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/Ts3jSessionClient.kt)（建连顺序：`connect` → `subscribeAll` → `requestGroupLists` → `publishSnapshot` → `emitStatus(CONNECTED)`）
  - [Ts3jControlCommands.kt](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/Ts3jControlCommands.kt)（`servergrouplist` 与 `channelgrouplist` 各 1,500 ms 超时预算）
  - [ConnectionCoordinator.kt](../../app/src/main/java/io/github/ts3mobile/app/service/ConnectionCoordinator.kt)（`onVoiceFrame` / `onTextMessage` / `onPoke` 在 `!connected` 时丢弃）
- **复现结果**：离线夹具实测顺序为 `CONNECTING → 订阅完成 → 开始查组 → 语音到达（被丢弃） → 查组返回 → CONNECTED`。
- **改造方案**：
  1. 保持现有握手、全频道订阅与拒绝处理不变；订阅完成后立即发布首份可用快照与 `CONNECTED`，让用户第一时间听见频道声音；
  2. 将 `requestGroupLists()` 移至 `CONNECTED` 之后的当前会话异步任务中执行，完成后单独发布一次快照更新以补齐组名与自定义组徽标；
  3. 异步查组不得抢占用户主动操作（如发消息、切频道），遇到断开、换服或切换身份时立即取消并做好会话代次隔离。

### 2. [P0-4] 大服快照构建与服务层代际锁争用语音投递
- **证据位置**：
  - [Ts3jEventAdapter.kt](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/Ts3jEventAdapter.kt)（仅在 `client.isConnected` 时尝试发布）
  - [SessionSnapshotStore.kt](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/SessionSnapshotStore.kt)（持协议锁统计人数、复制频道、全员昵称排序）
  - [StateAwareTeamspeakClientSocket.kt](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/StateAwareTeamspeakClientSocket.kt)（复制组映射与图标映射）
  - [ConnectionCoordinator.kt](../../app/src/main/java/io/github/ts3mobile/app/service/ConnectionCoordinator.kt)（`onSnapshotChanged` 与 `onVoiceFrame` 共用 `host.sessionGeneration.withActive`）
- **改造方案**：
  1. 先对大服事件发布次数、两处持锁耗时、语音回调到播放入队耗时打点采样；
  2. 合并展示用快照发布并按组资料修订复用不可变组映射，但**自身切频道、会话终止、成员静音与身份变化必须立即按序生效**；
  3. 缩短 `onSnapshotChanged` 在 `sessionGeneration` 锁内的工作范围（如将通知栏刷新等慢操作移出锁外），防止大服刷屏拖慢 `onVoiceFrame`。

### 3. [P0-5] 聊天自动预览与手动文件操作争用单传输槽
- **证据位置**：
  - [ChatInlineImageCard.kt](../../app/src/main/java/io/github/ts3mobile/app/ui/ChatInlineImageCard.kt)（`LaunchedEffect` 发起会话级 `scope.request`，滑离屏幕未取消排队）
  - [ChatInlineImageScope.kt](../../app/src/main/java/io/github/ts3mobile/app/ui/ChatInlineImageScope.kt)（串行加载与全局 `cacheVersion++`）
  - [Ts3jChannelFiles.kt](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/Ts3jChannelFiles.kt)（同会话文件传输唯一 busy 槽）
  - [ServerImagePreview.kt](../../app/src/main/java/io/github/ts3mobile/app/ui/ServerImagePreview.kt)（自定义图标与头像共用 16 槽 LRU；注：内置组徽标在 [ParticipantGroupIcons.kt](../../app/src/main/java/io/github/ts3mobile/app/ui/ParticipantGroupIcons.kt) 本地绘制，不走下载）
- **改造方案**：
  1. 卡片离屏时自动取消尚未开始的自动预览任务，并对同一附件请求去重；
  2. 为用户手动操作（发图上传、手动点开大图/保存）保留更高优先级，不让后台自动缩略图抢占导致报“忙”；
  3. 仅在非计费 Wi-Fi 条件下执行“仅 Wi-Fi”模式并在网络变化时复核队列；随后按实际字节采样决定自定义图标与头像的字节预算缓存大小。

### 4. [P0-2 / P0-1 / P1-8 / P1-9 / P1-10 / P1-16] 自维护 `ts3j`（`ts3mobile-2`）演进边界
- **已验证可优先评审的项**：
  - 仓库已具备互通验证记录的握手定宽补丁（见 [TS3J_WIDTH_CANDIDATE_2026-11-24_ZH.md](TS3J_WIDTH_CANDIDATE_2026-11-24_ZH.md)）；
  - `HighPrecisionTimer` 可选按需事件唤醒（离线已复现 49.8 Hz 闭麦空转与 160 ms 停顿后连续 7 次 `<10 ms` 追赶；须先通过短按/连按/门控停顿/松手止音测试，再用同机 30 分钟基线/候选/基线对照测实际功耗）；
  - `Ts3Debugging.debug` 关闭态跳过字符串拼接；
  - `PacketStatistics` 队首按时间淘汰 + 独立修正 `getSentPacketsLastMinute()` 误用 1 秒窗口的统计 Bug；
  - `AbstractTeamspeakClientSocket` 连接等待与保活超时从系统墙钟迁移至单调时钟；
  - 协议适配层细化 `probeLiveness` 返回状态，区分“未取得提交机会”与“已提交超时 / 传输关闭”。
- **必须先测后改的项**：
  - `readQueue` 语音分流（先用既有时间戳补丁 [VOICE_TIMING_AND_ACTUAL_DEVICES_2026-11-23_ZH.md](VOICE_TIMING_AND_ACTUAL_DEVICES_2026-11-23_ZH.md) 证明前段排队反复超过 20 ms 且影响听感）；
  - UDP 收包缓冲复用（须证明下游所有权已完全拷贝/移交）。
- **明确撤回的项**：
  - **原 `P0-3`（按 `generation` 缓存最终 AES 密钥或展开后的 `AESEngine`）已撤回**。`PacketTransformation.computeParameters` 在 SHA-256 输出后执行了 `key[0] ^= (packetId >> 8)`、`key[1] ^= (packetId & 0xFF)`，每包最终密钥均不相同。

### 5. [P1-6 / P1-7 / P1-11 / P1-12 / P1-13 / P1-14 / P2-15] 仅按实测热点推进的项
- **Compose UI 与冷启动**：`SessionSpeakerActivity` 已按集合变化 + 650 ms 防抖更新；仅在实机记录到滚动慢帧、输入延迟或冷启动首帧劣化时，再拆 `activeSpeakerIds` 局部订阅、优化 `ChannelParticipantRow` 测量或引入 Baseline Profile。
- **JNI 音频与编码复杂度**：`libopus` 的 `opus_encoder.c` 已在 RelWithDebInfo 下带 `-O3`，`rnnoise` 在 `arm64-v8a` 下已自动启用 `vec_neon.h`。先在中低端机采样编码 p95、帧截止违约与温升，确认热点后再考虑复用 PCM 缓冲或同码率盲听评估复杂度 `10 vs 6`。
- **APK 体积与 ABI 分发**：实测未签名 1.5.0 四 ABI 包为 16,692,578 B（四份 `libc++_shared.so` 在 ZIP 内占 4,672,964 B）。改 `c++_static` 须实测静态并入后的净体积收益；拆分 `arm64-v8a` 包须同步评估 [GitHubReleaseJson.kt](../../app/src/main/java/io/github/ts3mobile/app/updates/GitHubReleaseJson.kt) 的 `BUILDINFO v1` 单 `apkFile` 更新兼容与覆盖升级路径。

---

## 三、修订后分阶段落地顺序与验收原则

1. **第一阶段（修 1.5.0 确定性体感退化，同步建基线）**
   - 落地 **P0-0**（`requestGroupLists` 移至 `CONNECTED` 后异步补齐），补齐快服/慢服/拒查组/切服隔离回归测试；
   - 建立最小实机基线（常用机 + 中低端机，测联通耗时、首句延迟、双向切网成功率、30 分钟三种负载锁屏功耗）。
2. **第二阶段（解任务竞争与锁竞争）**
   - 落地 **P0-5**（聊天自动预览离屏取消 + 手动上传优先）、**P0-4**（快照合并 + 缩窄服务代际锁内耗时）、**P1-16**（切网探测状态细分与双向切网验收）；
   - 评估首次连接“先收听”引导，减少新用户进房点击步骤。
3. **第三阶段（小范围 `ts3j` `ts3mobile-2` 候选对照）**
   - 优先评审已有互通证据的握手定宽补丁；
   - 逐项对照验证 `HighPrecisionTimer` 事件唤醒、`Ts3Debugging` 守卫、`PacketStatistics` 窗口修正与单调时钟迁移，每项变更均保留可回退至 `ts3mobile-1` 的路径。
4. **第四阶段（纯热点驱动，无证据不动）**
   - 语音读队列分流、JNI/混音零分配、Opus 复杂度调整、UI 局部订阅拆分、Baseline Profile 与 ABI 分包均以实机可复现劣化为前提，避免无收益复杂度。
