# TS3 Mobile 1.5.0 性能优化落地与真机验收报告（2026-12-12）

- **对应审查与推进文档**：[PERFORMANCE_AUDIT_1.5.0_2026-12-11_ZH.md](PERFORMANCE_AUDIT_1.5.0_2026-12-11_ZH.md) · [PERFORMANCE_ROLLOUT_1.5_2026-12-12_ZH.md](../plans/PERFORMANCE_ROLLOUT_1.5_2026-12-12_ZH.md)
- **分支与生产依赖**：`feat/1.5.0`（`versionName = 1.5.0`，`versionCode = 20`），默认生产依赖保持 `com.github.monet4070:ts3j:ts3mobile-1`（未原地覆盖既有不可变 tag）。
- **测试设备与环境**：
  - 真机：Xiaomi 14（`23127PN0CC`，`arm64-v8a`，设备标识已脱敏）
  - 模拟器：Android 15 AOSP `arm64-v8a`（API 35）
  - 本地真实服务端：TeamSpeak 3 Server `3.13.7`（仅绑定 IPv4 回环端口，通过本地 USB 环回桥接转发至测试机）

---

## 一、已落地改动总览

### 1. 客户端与协议适配层（直接随默认 `1.5.0` 生效）
1. **P0-0 进房首句提速与防丢事件**（`Ts3jGroupCommands.kt`、`Ts3jSessionClient.kt`）：建连在全频道订阅完成后立即发布首份可用快照与 `CONNECTED`，将可选的 `servergrouplist` / `channelgrouplist` 查询移至当前会话可取消的异步任务中执行，并按会话代次与 socket 隔离防串写。说明：原两次查询的等待预算合计为 3,000 ms（各 1,500 ms）；若首次 `servergrouplist` 已进入 `ts3j` 串行命令队列，随后发出的聊天/切频道命令仍按 FIFO 排在其后，待 `servergrouplist` 返回后立即发出，而第二条 `channelgrouplist` 会让位给前台命令。
2. **P0-4 大服快照批量合并与锁粒度收窄**（`SessionSnapshotStore.kt`、`Ts3jGroupMetadata.kt`、`Ts3jEventAdapter.kt`、`ConnectionCoordinator.kt`）：按组资料修订复用不可变组映射、合并非关键展示刷新（300 事件突发夹具中快照发布从 301 次降至 33 次，降幅 89%），同时将通知栏更新移出 `sessionGeneration` 锁，避免阻塞 `onVoiceFrame`（成员音量计算与聊天上下文同步仍保持在锁内）。
3. **P0-5 / P2-15 文件传输优先级、离屏取消与缓存/重组精细化**（`ChannelFileTransferSlot.kt`、`ChatInlineImageCard.kt`、`ChatInlineImageScope.kt`、`ServerImagePreview.kt`）：
   - 显式手动操作（发图上传、点开大图、保存文件）预约下一个空闲传输槽并优先于后台自动缩略图与自动图标/头像队列（已开始的自动传输会继续完成）；
   - 聊天图片卡片滑离屏幕时，若最后一个可见卡片离开且自动任务未启动则立即撤销排队；用户启用“仅 Wi‑Fi”模式时，传输开始前复核 `NET_CAPABILITY_NOT_METERED`（新安装默认仍保持“始终自动预览”）；
   - 将 `ChatInlineImageScope` 的全局 `cacheVersion++` 替换为**按单附件 key 隔离的 `MutableState`** + `LruCache.entryRemoved` 同步回收，双附件回归实证加载一张图片时另一附件读者额外重组为 0 次；
   - 将 `ServerImagePreviewCache` 由共享 16 槽升级为**自定义图标（1 MiB）与头像（4 MiB）分桶字节预算 LRU**，防止小尺寸自定义图标与头像相互驱逐。
4. **P1-16 切网探测状态细分**（`Ts3SessionClient.kt`、`StateAwareTeamspeakClientSocket.kt`、`Ts3jClientSocket.kt`、`BoundedSessionCommands.kt`、`ConnectionMonitor.kt`、`ConnectionCoordinator.kt`）：区分本地命令队列竞争/排队未发出（`NOT_SUBMITTED`）、已发往底层超时（`UNCONFIRMED`）、收到应答（`SERVER_REPLIED`）与传输已关闭（`TRANSPORT_CLOSED`）。在保留与文本发送并行入队能力的同时，通过 `StateAwareTeamspeakClientSocket.writePacket` 追踪 `clientinfo` 对应的 `return_code` 是否真正离开本地 FIFO 队列发往底层：若探测在超时前仍卡在早先命令后面未发出，则归类为 `NOT_SUBMITTED` 而非 `UNCONFIRMED`，避免误触发重连。
5. **P2-15 首次连接“先收听”引导与独立 QA 包配置**（`FirstConnectPermissionDialog.kt`、`app/build.gradle.kts`）：新用户首次连接无需先授权麦克风即可直接进房收听；新增 `-PperformanceQa=true` 独立包名 `io.github.ts3mobile.app.perfqa`，与正式包数据完全隔离。
6. **可选按需唤醒客户端桥接**（`Ts3jMicrophoneBinding.kt`、`CaptureVoiceBuffer.kt`、`OpusMicrophoneCapture.kt`、`MicrophoneVoiceSource.kt`）：通过反射探测 `LocalTeamspeakClientSocket.setMicrophone(Microphone, boolean)` 与 `signalMicrophone()`，在默认 `ts3mobile-1` 下无损回退至原轮询路径，在 `ts3mobile-2` 候选下自动切换按需事件唤醒。

### 2. 自维护 `ts3j` 可复现补丁与组合候选（`tools/ts3j-patches/`）
已归档并通过独立 Java 探针验证 `0002–0007` 共 6 个零冲突补丁，并在 [build-ts3j-from-source.py](../../tools/build-ts3j-from-source.py) 中新增一键组合配置 `--performance-candidate ts3mobile-2-candidate`：
- `0002-handshake-unsigned-width.patch`（`TS3J_UNSIGNED_WIDTH_OK`）
- `0003-statistics-minute-window.patch` + `0005-statistics-queue.patch`（`TS3J_STATISTICS_MINUTE_OK`；桌面 JVM 15,000 条样本写路径压测五轮中位数约 7.73 µs → 32.5 ns/包）
- `0004-disabled-packet-logging.patch` + `0006-monotonic-session-deadlines.patch`（`TS3J_MONOTONIC_WAIT_AND_KEEPALIVE_OK`，覆盖状态等待与 keepalive 超时跨越 `Long.MAX_VALUE` 边界）
- `0007-on-demand-voice-sender.patch`（`TS3J_ON_DEMAND_IDLE_TALKSPURT_AND_PACING_OK`）

---

## 二、真机与本地服务器实测数据

### 1. Xiaomi 14 USB 环回实测：轮询 vs 按需唤醒 vs 组合候选
测试方法：[OnDemandVoiceDeviceProbeTest.kt](../../app/src/androidTest/java/io/github/ts3mobile/app/ui/OnDemandVoiceDeviceProbeTest.kt)，每轮连接全新重启的本地真实 `ts3server`，先静默空闲 30 秒记录 `isReady()` 唤醒次数与 `Process.getElapsedCpuTime()`，再连续执行 20 次注入合成编码帧 → 对端收到首帧延迟（µs）→ 松开后 100 ms 零残余帧校验。

| 对比版本（Xiaomi 14 真机，`perfqa` 隔离包，单轮 30 s + 20 次） | 30 s 空闲 `isReady()` 次数 | 30 s 空闲进程 CPU | 首帧到达 `p50` | 首帧到达 `p95` | 松开后残余帧 |
| :--- | ---: | ---: | ---: | ---: | :---: |
| 基线轮询（`ts3mobile-1`） | 1,500 次（50 Hz） | 865 ms | 18.87 ms | 21.84 ms | 0 / 20 |
| 仅按需唤醒（`voice-on-demand` / `0007`） | **0 次（−100%）** | **616 ms（−28.8%）** | **11.03 ms（−41.6%）** | **12.96 ms（−40.7%）** | 0 / 20 |
| 组合候选（`ts3mobile-2-candidate` / `0002–0007`） | **0 次（−100%）** | **581 ms（−32.8%）** | **11.70 ms（−38.0%）** | **18.35 ms（−16.0%）** | 0 / 20 |

> **口径说明**：
> 1. 上述首帧延迟覆盖“向发送端注入编码帧 → 经 USB 环回与本地 TS3 Server → 对端 `onVoiceFrame` 回调”，不含物理麦克风采集起音与蓝牙播放链路耗时。
> 2. 组合候选单轮空闲 CPU（581 ms）相比仅 `0007`（616 ms）少 35 ms，但单轮差值落在噪声范围内，尚不能归因到日志或统计补丁；同时组合候选单轮 `p95`（18.35 ms）高于仅 `0007`（12.96 ms，+5.39 ms），需在多轮 A/B/A 复测中继续确认尾延迟稳定性后再决定最终发布的补丁组合。

### 2. 本地真实 TS3 Server 协议探针
- **并发文件下载 + 实时语音时间戳基线**（`LocalChannelFilesProbeTest`，`voice-timing` 补丁）：424 帧采样，`UDP-to-callback p95UpperUs = 500 µs`（0.5 ms，远低于 20 ms 帧周期）。
- **独立候选与组合候选互通**：`voice-on-demand`、`monotonic-deadlines`、`ts3mobile-2-candidate` 均通过 `LocalOnDemandVoiceProbeTest`、`LocalGroupReadinessProbeTest`、`LocalChannelFilesProbeTest`、全量 `:ts3-protocol:test` 与 R8 混淆 `:app:assembleRelease`。

### 3. 第四阶段实测基线与决策结论

| 审查项 | 实测数据与证据 | 决策 |
| :--- | :--- | :--- |
| **P1-10**（`readQueue` 语音分流） | 本地并发文件+语音实测 UDP→回调 `p95 <= 0.5 ms`（远低于 20 ms 帧周期）；大服高并发 UDP 命令突发属另一待测负载 | **暂不改动**，保持单队列简洁性 |
| **P1-11/12/13**（`audio-opus` JNI / Opus 复杂度 / 混音器） | Xiaomi 14 实跑 29 项原生音频测试（含 3,000 帧 / 60 秒连续编解码与 RNNoise 实时预算校验）整套测试总耗时 8.95 秒；该总耗时不直接等同于单帧余量换算，需以中低端机单帧耗时与帧违约率为准 | **暂不改动**，待中低端机单帧采样确认热点后再评估 |
| **P1-9**（`ts3j` UDP 收包缓冲复用） | 审计确认所有 `PacketBody*.read(ByteBuffer)` 均未逃逸持有 `buffer.array()`，仍需进一步核清 `NetworkPacket` 生命周期与分配热点 | **暂不改动**，待分配剖析确认显著热点后再评估 |
| **P1-14**（APK 包体与 ABI 分发） | 1.5.0 四 ABI 未签名 APK 整包约 16.69 MB（ZIP 压缩载荷 16.54 MB，其中 4 份未压缩 `libc++_shared.so` 共 4.67 MB、4 份 `libts3opus_jni.so` 共 7.57 MB、DEX 3.06 MB） | **保持当前单包策略**，避免破坏 `BUILDINFO v1` 单 `apkFile` 更新校验 |
| **P1-6 / P1-7 / P2-15 Baseline Profile** | 聊天图片已改为按单附件 key 精细刷新并由双附件回归实证 0 次无关重组；全屏重组与大服滚动帧时间、冷启动待实机慢帧数据触发 | **已完成核心图片重组隔离**，其余热点驱动 |
| **~~P0-3~~**（按 `generation` 缓存最终 AES 密钥） | `PacketTransformation.computeParameters` 字节码偏移 131–171 确认每包异或 `packetId` | **永久撤回** |

---

## 三、全量质量门禁与自动化回归结果

- **仓库隐私扫描**：通过（无明文服务器地址、IP 字面量或未跟踪密钥文件）。
- **代码格式（`ktlintCheck`）**：`:ts3-protocol`、`:audio-opus`、`:app` 全通过。
- **JVM 单元测试**：全量通过（含真实 `ts3j` FIFO 命令队列的慢查组前台排程与切网探测占线回归）。
- **Python 工具测试**：36 / 36 通过（含 `ts3mobile-2-candidate` 补丁/探针单测）。
- **静态分析与 Release 构建**：`:app:lintDebug`、`:app:lintRelease`、`:app:assembleRelease` 全通过。
- **Android 15 模拟器 UI/缓存回归**：33 / 33 通过（覆盖 `ChatInlineImageUiTest`、`ServerImagePreviewCacheTest`、`FirstConnectPermissionDialogTest`、`ChatAttachmentDialogTest`、`MemberDetailsAndModerationUiTest`、`SessionJourneyRegressionTest`、`SettingsNavigationTest`）。
- **Xiaomi 14 真机原生音频回归**：29 / 29 通过。

---

## 四、后续发布 `ts3mobile-2` 前置核验项

当前默认构建仍安全锁定 `ts3mobile-1`；将已验证的 `ts3j` 补丁正式推送至 `monet4070/ts3j` 并发布 `ts3mobile-2` tag 前，需按 [PERFORMANCE_ROLLOUT_1.5_2026-12-12_ZH.md](../plans/PERFORMANCE_ROLLOUT_1.5_2026-12-12_ZH.md) 补齐以下真机人工验收并留存每轮原始数据：
1. **30 分钟锁屏功耗多轮 A/B/A 对照**（覆盖旧轮询、仅 `0007`、完整候选 `0002–0007` 三组，确认 CPU 收益稳定性与 `p95` 尾延迟表现）；
2. **真实蓝牙耳机 / 扬声器路由切换 + 人声短词起讲 / 松手止音**实麦听感确认；
3. **真实 Wi‑Fi ↔ 5G 双向切网各 5 次**（统计保留同一会话 / 自动回原频道 / 手动恢复及 521 复现情况）。
