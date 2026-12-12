# TS3 Mobile 1.5.0 用户体验修复方案与执行计划

2026-12-12 · 设计稿，待实施 · `feat/1.5.0` · `189b3c0` 加审查时的工作树 · versionCode 20

**先查明管理员移频的语音转发边界，同时修复备用身份丢失。** 其他工作可以独立合入候选包。按现有验收标准，用户确认前新频道收到语音载荷仍会阻断正式发布。本文不代表任何修复已经完成。

## 1. 版本范围与次序

| 顺序 | 用户目标 | 本轮交付 | 优先级 |
| --- | --- | --- | --- |
| ① | 被移频后，未经本人确认不会向新频道讲话 | 双端复验、客户端撤权检查、服务端能力结论 | 现有发布阻断项 |
| ② | 保存当前连接后，下次继续使用同一身份 | 继承在线身份，换服时重新核对 | 高，建议发版前完成 |
| ③ | 找得到备用身份保存的消息 | 按当前身份读取，离线可切换，删除范围清楚 | 中 |
| ④ | 点击连接之前知道将进入哪里 | 收藏标记与本次实际提交目标一致 | 中 |
| ⑤ | 小屏上看清准备操作的成员 | 为昵称留出空间，保留触控目标和发言状态 | 中 |
| ⑥ | 知道什么情况下会用流量、什么会留在本机 | 校准设置提示及中英文隐私说明，复核预览策略 | 发版资料需同步 |
| 贯穿全程 | 升级不丢数据，失败用例有结论 | 兼容两代升级校验工具，复核横幅与通知 | 验证基础 |

**已确认不改的交互。** 主动或被动切换频道均保留频道文字草稿和发言申请说明。不强制清空，不新增确认弹窗。普通频道消息仍向点击发送时的当前频道提交，切换期间暂停发送，私聊独立。发言申请弹窗显示当前频道，用户点击后才提交。这项按低优先级观察，原审查中的高优先级建议已撤回。只做一次 A → B、未点击不提交、私聊目标不变的回归。

本次沿用默认 `ts3mobile-1`、现有身份库、收藏和表单 v1/v2 编码、历史存储与音频管线。无新数据库、公共 API 或配置格式变更。排除实验性 fork、全局列表重写和新引导流程。参见 [ADR 0042](../decisions/0042-opt-in-local-chat-history.md)、[ADR 0048](../decisions/0048-chat-images-moderation-groups-and-profiles.md)、[ADR 0049](../decisions/0049-channel-voice-and-command-admission.md)。

## 2. 语音移频先定位，再决定改哪里

### 2.1 分开计算三个时间段

[小米 14 双端验收](../testing/PHYSICAL_TWO_ENDPOINT_ACCEPTANCE_1.5.0_2026-12-12_ZH.md)使用隔离 Debug 包。人为延迟下行通知 838 / 877 ms，两轮新频道各收到 42 个 Opus 载荷帧，放行后各再收到 2 帧和一个结束标记。手动移频等待期间为 0 帧。载荷可能是静音或环境声。这组结果不能说明日常发生率。

| 区间 | 需要回答的问题 | 行动 |
| --- | --- | --- |
| 服务器已换路由 → 手机首次确认是本人移频事件 | 通知被延迟时，手机能否区分仍在原频道和已被移动 | 用同一上行、不同下行延迟做对照。核对服务端能否在切换路由前阻止该用户的语音转发 |
| 手机识别事件 → 旧授权失效 | 构建快照、锁等待、应用回调是否让旧授权继续出帧 | 在测试构建定位各时点。若能稳定复现额外出帧，将旧访问的发送资格提前撤销 |
| 旧授权失效 → 用户恢复 | 是否存在旧帧、排队发送、错误重开或仅剩已在途的包 | 对照发送端交帧与接收端到达记录，分别统计载荷与结束标记。恢复前不得交付旧授权的新载荷 |

**通知放行不等于客户端收到事件。** 不能直接把后两帧归因于客户端。测试在同一台主机记录服务器位置确认、延迟解除和两端收包。手机端用单调时钟记录事件、撤权、交帧和恢复的相对顺序。用轮次和可关联的帧序号对齐，缺少关联证据时标为归因未知。服务器查询时刻只是观察点，计数从移频操作前开始。只保留时间、模式、匿名轮次、计数和包摘要，不采集语音内容或身份材料。

### 2.2 客户端的最小修复

1. 先用可控的事件次序和阻塞点写回归。跟踪 [本人移频事件](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/Ts3jEventAdapter.kt) → [快照交付](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/Ts3jSessionClient.kt) → [连接协调器](../../app/src/main/java/io/github/ts3mobile/app/service/ConnectionCoordinator.kt) → [频道策略](../../app/src/main/java/io/github/ts3mobile/app/service/ChannelVoicePolicy.kt) → [编码帧出口](../../app/src/main/java/io/github/ts3mobile/app/service/MicrophoneVoiceSource.kt)。现有出口已在取帧前后检查授权，先验证缺口在哪。
2. 若卡在快照构建或交付，优先在协议适配器识别到**当前连接的本人确实换频道**时，同步封住当前麦克风源的旧访问。用当前连接代次和访问版本隔离迟到事件，取帧跨越撤权时丢弃结果。尽量复用现有授权版本。若需要跨模块通知，先评审内部适配接口，避免持协议锁回调 Android 服务、阻塞收包或再造一套频道状态。
3. 若帧已经交给 TS3j，单查 [话段出口](../../ts3-protocol/src/main/kotlin/io/github/ts3mobile/protocol/TalkspurtMicrophone.kt) 至实际发送之间的等待。只有确认存在可撤销的排队载荷，才评估在最后可控位置拦截。不尝试追回已发出的网络包。若客户端已及时停止，不为减小数字重复增加锁或延迟。
4. 正常手动移频继续先停麦，目标确认后按原前后台规则恢复。被意外移频、被拒或位置未知时保持暂停，明确显示实际频道及“恢复发言 / 关闭麦克风”。持续模式由本人恢复，按住说话与浮窗旧按压失效，必须重新按下。A → B → A、迟到授权、重连和旧会话回调均不得复活旧帧。其他成员移动、同频道重复通知不得打断正常讲话。

### 2.3 保留现有发布标准

服务器先改变路由且没有提前通知时，正常讲话的客户端在收到事件前没有可靠信号可以判断接收者已变化。缩短手动移频的 1 秒等待、改成按住说话、增加提示或依据丢包猜测，都不能单独证明新频道收包为零。

- **先验证服务端能力。** 在隔离环境核对当前支持的服务器和协议是否能在转发切换前暂停上行转发，覆盖管理员直接移动和其他入口，并且只在用户恢复后放行。已移动后才发出的静音命令存在竞态。若仅定制服务器具备这一能力，结论限于该环境。
- **能实现时**，先验证旧包、并发移动、恢复重复点击、断线和重连，再用默认候选包复验。部署依赖、失败行为和兼容范围需单列决策记录。受控服的通过结果不能替代普通服务器的验证。
- **无法实现或证据不足时**，保留原门禁失败状态，继续内部候选验证。若维护者决定接受通知前的协议限制，单独记录适用服务器、残余风险、客户端停止时点、双端计数和用户告知，再重新决定发布。不能把“收到事件后停止”记为原零帧门禁通过。

### 2.4 双端复验表

使用隔离服务器、手机和两个独立接收端。先确认原频道能收到连续测试音，恢复后确认目标频道也确实能收到，排除静音或断链造成的假通过。

| 场景 | 通过条件 |
| --- | --- |
| 常开被管理员移频，A → B / B → A，正常下行和约 850 ms 人为延迟 | 建议每种组合连续 3 轮。每轮到用户明确恢复前，新频道有效载荷均为 0。每轮单列结果，不能取平均 |
| 音量门控已触发、按住说话未松手、浮窗正在发言时被移动 | 各做正常与延迟对照。沿用相同零帧标准，旧按压和缓存失效。恢复后的新话段可辨 |
| 手动换频道、密码错误、移频超时、重连进房 | 使用[已有对照](../testing/TS3J_CHANNEL_AND_COMMAND_VERIFICATION_2026-12-12_ZH.md)。未授权频道 0 帧，被拒不向原频道自动开麦，成功进入后符合原有恢复规则 |
| 快速往返、期间关麦、权限迟到、锁屏与蓝牙断开 | 旧授权不恢复，关闭优先，保留后台限制和防外放静音。首次收听无需录音权限 |

建议先跑一次最容易失败的延迟常开场景。若仍有载荷，就记录失败并定位原因，避免在同一个失败版本上重复整套测试。

## 3. 其余五项按用户操作修复

### ② 保存当前连接时保留身份

**复现。** 模拟备用身份在线，选择“保存当前连接”，只填名称。新收藏记住了频道，`identityProfileId` 却为 `null`。再次填表为空，[服务](../../app/src/main/java/io/github/ts3mobile/app/service/TeamSpeakService.kt)会读主身份。此前模拟器验证至填表，实际登录身份仍需独立复验。

- [BookmarkDialogs](../../app/src/main/java/io/github/ts3mobile/app/ui/BookmarkDialogs.kt) 创建新收藏时从 `active.connection.identityProfileId` 预选当前身份。主身份仍为空，保留当前频道校验和两种密码默认不复制。普通“新建收藏”继续使用现有规则，允许用户明确改选。
- [BookmarkDraft](../../app/src/main/java/io/github/ts3mobile/app/bookmarks/BookmarkDraft.kt) 沿用地址去空格、忽略大小写和数字端口等价规则。绑定过备用身份的草稿真正换服时，清除旧绑定、密码和频道，在现有身份选项处提示“服务器已更改，请重新选择身份”。以仅存在于草稿的“待选择”状态区分尚未决定和明确选择主身份。此时展示身份栏，选定前禁用保存，改回原地址不自动恢复敏感值。原本使用主身份时不追加操作。
- [BookmarkEditor](../../app/src/main/java/io/github/ts3mobile/app/ui/BookmarkEditor.kt) 区分身份加载中、已失效和读取失败。保留连接令牌、频道选择和保存版本校验。绑定失效时不偷偷使用主身份，提供重试或显式改选。旧收藏里缺失的绑定没有可靠来源，不批量补写。备份导出仍不含本机绑定。

**完成条件。** 主身份、备用身份各走一遍保存 → 断开 → 收藏直连和填表连接，核对测试对端识别的身份与预期一致，只留匹配结果。覆盖换端口、等价地址、只改频道、手动切回主身份、身份被删、替换连接及读库失败。回归入口为 `CurrentConnectionBookmarkTest`、`BookmarkDraftTest`、`BookmarkEditorTest`、`IdentityProfileAndBookmarkBindingTest`。

### ③ 让备用身份看见自己的聊天历史

**复现。** 已开启历史，主身份 0 条，备用身份 1 条。模拟备用身份在线，浏览器显示空。写入端 [SessionChatController](../../app/src/main/java/io/github/ts3mobile/app/chat/SessionChatController.kt) 按实际连接身份归档，[AppSettings](../../app/src/main/java/io/github/ts3mobile/app/ui/AppSettings.kt) 只传主身份读取函数。

1. 在线从当前会话的 `bookmarkConnection` 解析身份。有连接且档案 ID 为空才按主身份读取，备用身份通过 [IdentityProfileRepository](../../app/src/main/java/io/github/ts3mobile/app/identity/IdentityProfileRepository.kt) 的摘要解析 UID。连接信息尚未就绪时先显示加载，重连中不自动展示主身份。档案缺失或不可读时明确提示，不读取私钥，不创建新身份。
2. 离线默认主身份，有备用档案时可在历史页切换现有身份，页头标明查看范围。切换只影响本次浏览，不改连接身份。若原身份已删除，不以同名新档案接管旧记录。
3. 在 [ChatHistoryBrowser](../../app/src/main/java/io/github/ts3mobile/app/ui/ChatHistoryBrowser.kt) 将身份、会话和读取版本纳入加载、选中会话及删除确认的有效范围。切换时先清空旧结果和旧确认框，取消在途读取，忽略迟到结果。继续按 UID 查询。删除单会话只影响所选身份，关闭历史或“清空全部”仍影响所有身份，在确认文案中写清楚。

**完成条件。** 用同服同频道的两个身份各写不同的合成消息。在线、离线、切换、断开和重启后只展示选择的身份。验证读取期间切换、删一个会话不影响另一身份、全量清除和不可读档案。扩展 `ChatHistorySettingsTest`、`ChatHistoryControllerTest` 并增加纯 JVM 的身份选择测试。保留默认关闭、7 天、500 条和 512 KiB 总限制。

### ④ 让“已填入”和连接目标一致

**复现。** 选择收藏 Studio 后提交目标为频道 17。点同服最近记录或重建 ViewModel 后，目标为服务器默认频道，界面仍像完整应用了收藏。[使用指南](../USER_GUIDE_ZH.md)允许用收藏名识别服务器，不能由别名推导凭据或目标。

| 操作 | 连接页反馈 | 提交目标 |
| --- | --- | --- |
| 明确选中带默认频道的收藏 | 标记“已填入”，连接按钮可用收藏名，显示“目标频道 #17” | 17，沿用现有密码规则 |
| 点同服最近记录、重新载入记忆表单、换地址或端口后目标已清空 | 最近列表仍可显示别名。带频道的收藏取消“已填入”，主按钮回到“连接”。有歧义时显示“服务器默认频道” | 无指定频道，不带旧频道密码 |
| 无默认频道的唯一收藏且表单完整匹配 | 保留现有匹配和短名称规则 | 无指定频道 |
| 同服多个收藏、收藏已变更或读取失败 | 不推测命中的收藏，连接前仍按实际目标显示 | 按当前有效表单，未重新选择时不暗中应用其他收藏 |

[MainViewModel](../../app/src/main/java/io/github/ts3mobile/app/MainViewModel.kt) 用一个内存对象统一持有本次选择的收藏 ID、修订、频道及频道密码，替代分散字段。UI 仅观察不含密码的目标摘要。表单值相同、只有频道被清空时也必须触发重绘。提交和显示从同一份选择派生，沿用直连前的版本核对。用 [ConnectionServerLabels](../../app/src/main/java/io/github/ts3mobile/app/ui/ConnectionServerLabels.kt) 统一按钮与 [列表](../../app/src/main/java/io/github/ts3mobile/app/ui/ServerHistorySection.kt) 的匹配要求。频道密码不进入持久表单、日志或可恢复 UI 状态。

**完成条件。** `ConnectionServerLabelsTest`、`ServerHistoryPrefillTest` 和新增的 ViewModel / Compose 联合用例逐项比对上表中的按钮、标记及最终请求。区分旋转保留同一 ViewModel 和进程重建。覆盖身份、昵称和密码变化，以及权限请求期间已排队的连接使用原请求快照。

### ⑤ 小屏成员行优先显示昵称

**复现。** 标准字号、深度 3、三个组标，成员行宽度 320 / 360 / 390 dp 时，昵称实测约 0 / 29 / 59 dp。组件仍保留“戳一下”按钮。宽度指行可用宽度。

- [ChannelParticipantRow](../../app/src/main/java/io/github/ts3mobile/app/ui/ChannelParticipantRow.kt) 基于实际可用宽度安排语音状态、昵称和 48 dp 操作位。空间不足时先压缩过深缩进，同步修正树线。再用 [ParticipantGroupIcons](../../app/src/main/java/io/github/ts3mobile/app/ui/ParticipantGroupIcons.kt) 将组标从最多三个收至一个或隐藏，在详情保留完整信息。
- 发言申请、优先发言、本地静音或音量标记同时出现时，允许次要信息换到下一行。保留昵称字号、完整无障碍名称、发言状态和长按入口。只在容器测宽一次，避免每个成员反复测量，行高变化时按实际边界更新拖拽命中区域。

**完成条件。** 建议标准字号、320 dp、深度 3、三个组标时昵称至少 80 dp，同时用“甲队小陈 / 乙队小林”等相邻样本验证可辨。覆盖 320 / 360 / 390 dp、深度 0 / 3 / 更深、中英文、1.0 / 1.3 / 1.8 倍字体，检查语音、静音、申请和多组标组合。用 `ChannelMemberActionsTest` 和独立布局用例验证文字实际宽度、48 dp 触控区、详情、TalkBack 与拖动目标，留同场景前后截图。

### ⑥ 图片预览与头像留存说清楚

**本次建议保持已有预览选择和新装默认“始终”。** 目前[偏好实现](../../app/src/main/java/io/github/ts3mobile/app/settings/ChatImagePreviewPreferences.kt)和 `ChatImageFeatureTest` 已定义这个默认值。先修正说明，避免在收尾阶段悄悄改变用户已选择的行为。改为默认仅非计费 Wi-Fi 可另作产品决定，不作为本次发布前置条件。

- 在“设置 → 频道与聊天 → 聊天图片自动预览”及中英文指南注明“始终”包含移动数据，同服支持的图片单张自动预览上限 4 MiB，手动预览上限 10 MiB。仅 Wi-Fi 要求非计费 Wi-Fi。进入队列后按开始传输时的策略复核。外链仍不自动访问，导出文件仍需用户主动保存。
- 区分[会话预览与短时暂存](../../app/src/main/java/io/github/ts3mobile/app/ui/ChatInlineImageScope.kt)和[本人头像缩略图](../../app/src/main/java/io/github/ts3mobile/app/appearance/OwnAvatarCache.kt)。后者按服务器、端口和本机身份档案区分，最长边 128 px，最多 32 份，存于应用私有且排除备份的目录，断开后可能保留。当前连接确认无头像时清理对应条目。不要承诺所有图片只在内存里。
- 同步 [中文隐私说明](../../PRIVACY_ZH.md)、[英文隐私说明](../../PRIVACY.md)、[中文指南](../USER_GUIDE_ZH.md)、[英文指南](../USER_GUIDE.md)、ADR 0048 的设置路径和两种语言的界面文案。若偏好写入失败，界面应显示失败并允许重试。读取异常应保守地停用自动下载，明确区分未设置与读取失败。

**完成条件。** 用 `ChatImageFeatureTest`、`ChatInlineImageUiTest`、`SettingsNavigationTest` 和 `ConnectionOwnAvatarTest` 覆盖三种模式、计费网络、排队时切网、超限、外链、偏好故障、换服、换身份和重启。对照实际请求次数和文件生命周期核对文案。无需访问真实外部网址。

## 4. 先修验证工具，再按批次合入

上一轮有 1,353 项 JVM 测试通过、10 项需夹具跳过，Android 15 应用非人工测试 485 通过、1 跳过、2 失败，音频 45 通过，Python 44 通过。这是修复前基线。临时探针只证明当时的观察值，正式回归需改成对**预期行为**的断言。

| 问题 | 操作与判定 |
| --- | --- |
| [升级探针](../../app/src/upgradeSmokeTest/java/io/github/ts3mobile/app/upgrade/UpgradeDataProbe.java) 在 versionCode 20 失败 | 用精确参数类型识别表单 4 / 5 参数、收藏 10 / 11 参数。只有缺少新签名才尝试旧签名，新签名补空身份。构造失败不能吞掉，未知签名明确报错。保留原始文件、密钥、应用 UID、身份、两类密码、调音、旧备份断言。用全新模拟器从 19 覆盖到 20 一次跑通，再独立测 20 的绑定往返。此前临时适配通过不能代替仓库工具通过 |
| [欢迎横幅](../../app/src/androidTest/java/io/github/ts3mobile/app/ui/MemberDetailsAndModerationUiTest.kt) 精确匹配首行 | 在 `server_welcome_banner` 内核对两行完整可见文本，关闭和切页后检查整个节点消失，另测新会话重新展示。保留多行夹具 |
| [戳一下通知](../../app/src/androidTest/java/io/github/ts3mobile/app/service/PokeNotificationsTest.kt) 全量超时、单跑 3/3 通过 | 分开记录等待通知出现和清除。核对权限、通知频道、可见性和用例间清理，先原顺序跑，再与干扰项组合复跑。出现稳定故障才改生产逻辑。不能靠加长固定休眠、跳过或重试覆盖首轮失败 |

### 建议提交顺序和投入

按单人开发估算 **约 5–7 个工作日可完成移动端修复与首轮复验**，假设隔离服务器、对端和测试手机可用。不含服务端改造、额外兼容性研究及等待签名的时间，无法据此承诺正式发布日期。

| 批次 | 预计投入 | 依赖与交付 |
| --- | --- | --- |
| A | 0.5–1 天 | 保存基线与测试环境信息。修正升级探针、横幅断言，定位通知失败阶段。立即预约双端环境 |
| B | 1–1.5 天 | 先重放语音延迟场景，按第 2 节定位后再改客户端。当天给出服务端能力已验证、不可用或待核实的结论。若卡在服务端，继续 C–F |
| C | 1 天 | 按②、④分别提交收藏身份和连接目标修复。每项带独立测试，再跑一次保存到重连的联合用例 |
| D | 0.5–1 天 | 按③修复历史身份选择和删除范围。与 C 共用合成身份，不依赖 C 的 UI |
| E | 1 天 | 按⑤、⑥分别提交小屏布局、预览错误处理与双语文档。无关界面不改 |
| F | 1–1.5 天 | 固定候选提交、依赖和 APK 摘要，重跑自动化、覆盖升级、设备及双端验收，逐项填写发布记录 |

**拆分与回退。** 大文件先由独立测试锁定行为。`ConnectionCoordinator`、`MicrophoneController`、`TeamSpeakService` 和 `Ts3jSessionClient` 只接入必要信号，频道策略和出帧授权仍由现有组件负责。收藏身份变更放在 `BookmarkDraft`，目标摘要和匹配规则从 `MainViewModel`、`ServerHistorySection` 分离。身份解析与成员行宽度各用小型纯函数独立测试。先接入新规则并迁移调用点，测试通过后移除重复逻辑。工具、生产改动和对应回归可独立定位，每项按提交回退，保留用户数据和现有格式。若回退重新引入身份误用或语音风险，停发候选并重新验收。已安装用户使用更高版本号修复，避免强制降级或清空应用数据。

## 5. 复验命令与发布记录

在项目根目录按 [贡献指南](../../CONTRIBUTING.md) 准备 JDK 17 和 Android SDK。以下为实施后使用的主路径，设备测试沿用 [Android CI](../../.github/workflows/android.yml) 的非人工测试过滤。

```sh
./gradlew quality :ts3-protocol:test --rerun :audio-opus:testDebugUnitTest --rerun \
  :app:testDebugUnitTest --rerun :audio-opus:lintDebug :app:lintDebug :app:lintRelease \
  :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease --no-build-cache
python3 -m unittest discover -s tools/tests -p 'test_*.py'
pwsh -NoProfile -File tools/check-repository-privacy.ps1
node tools/check-identity-backup-vector.mjs | cmp app/src/testFixtures/resources/identity-backup/v1.properties -
git diff --check v1.4.0
```

仅连接专用测试模拟器，测试包可能修改本机测试数据和通知设置。

```sh
./gradlew :app:connectedDebugAndroidTest --max-workers=2 \
  -Pandroid.testInstrumentationRunnerArguments.notAnnotation=io.github.ts3mobile.app.ManualInstrumentation
./gradlew :audio-opus:connectedDebugAndroidTest --max-workers=2 \
  -Pandroid.testInstrumentationRunnerArguments.notAnnotation=io.github.ts3mobile.audio.opus.ManualInstrumentation
```

升级校验另用未装应用或探针的全新模拟器。将 `UPGRADE_SERIAL` 设为其序列号，`BASELINE_APK` 指向用同一开发证书构建的 `v1.4.0` Debug 包，设置好 `ANDROID_HOME`。保留失败环境以便调查。

```sh
python3 tools/check-upgrade-compat.py --device "$UPGRADE_SERIAL" \
  --baseline-apk "$BASELINE_APK" --candidate-apk app/build/outputs/apk/debug/app-debug.apk \
  --include-tuning --include-legacy-backup
```

### 候选包验收清单

每项记录版本、构建摘要、环境、首轮结果、复验结果、证据路径及未覆盖范围。未测项明确保留，合成数据与真机证据分开。

- [ ] **语音**　默认候选包的双端结果满足第 2 节现行标准。若未达标，在发布记录中保留失败结论和待决事项。
- [ ] **身份**　保存当前连接、跨服编辑、再次登录、历史读取与删除均未串用身份。无真实 UID、口令、地址或聊天内容进入诊断日志。
- [ ] **体验**　提交目标与页面一致，窄屏成员可辨，预览模式和实际行为一致，聊天草稿与发言申请维持既有交互。
- [ ] **自动化**　格式、编译、静态检查、JVM、工具、隐私和设备套件通过。登记所有有条件跳过项和警告，排查新失败。仓库升级探针未经临时补丁即可完成 19 → 20。
- [ ] **真机与发布资料**　复核真人首词、松手收尾、蓝牙断开、后台回前台、真实 Wi-Fi ↔ 蜂窝及断线恢复。按[发布流程](../release/README.md)单独验证正式证书、签名包覆盖升级和可安装性。Debug 探针不用于正式包。
- [ ] **文档**　按最终行为同步 README、架构、使用指南、隐私说明、变更日志和相关决策。将验收结果、未覆盖项和发布决定归档到 `docs/release/`，保留本计划与原始验收作对照。
