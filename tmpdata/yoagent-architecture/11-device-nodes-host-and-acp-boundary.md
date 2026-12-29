# 11 热插拔 Device Node 联邦、宿主分层与 ACP 协议边界

> **所属层**：L3 宿主与穿戴边缘层（`:lib_device_skill` + `:biz_ggec_*` + `:app`）  
> **设计原则**：Skill 与 Tool 正交拆分 · 多穿戴设备热插拔联邦与仲裁 · Provider 极薄化 · 单一音频焦点 · 预留 ACP 协议缝

---

## 一、`lib_device_skill` 正交重构（Skill vs Tool 解耦）

每个硬件业务模块（`:biz_ggec_record`、`:biz_ggec_hs`、`:biz_ggec_wy` 及未来穿戴设备）在自身 `internal/skill/` 包内自治实现统一契约，将**声明式指导**与**可执行动作**彻底分开：

| 正交构件 | 语义定位 | 注入 Harness 目标 | 强制工程契约 |
|---|---|---|---|
| **`DeviceToolSpec` + `DeviceToolExecutor`** | 原子硬件操作（`GET`/`SET`/`ACTION`/`MEDIA_CAPTURE`） | `ToolPort.registerSourceTools("node." + nodeId, ToolOrigin.HOST_ENDPOINT, ...)` | ① 每次执行强制挂载 **`timeoutMs` 超时兜底** + **`AtomicBoolean` once-guard**；<br>② 开关枚举为空时**动态省略该操作**（禁止生成 `"enum":[]`）；<br>③ 未知机型**默认最小权限只读集合**；<br>④ 非法 JSON 严格返回 `INVALID_ARGUMENTS`；<br>⑤ 媒体返回字节受上限校验与单次引用传递 |
| **`DeviceSkillDocument` (`SKILL.md`)** | 设备简介、适用场景与多步操作指南 | `SkillEngineImpl` 动态技能源 **`HOST_DYNAMIC_NODE`（rank 60）** | 仅在节点连接、断连或能力摘要哈希**真实变化**时触发增量同步，彻底杜绝按键/VAD 事件触发重注册风暴 |

- **包归位纪律**：硬件 `DeviceSkill` 实现一律置于各 `biz_ggec_*/internal/skill/` 包内，模块 `api/` 仅暴露纯契约与工厂入口。
- **共享端点基类**：HS / WY 等同形态蓝牙耳机复用通用 `AudioEarbudEndpointAdapter` 基类，连接后机型目录刷新主动发射 `ToolsChanged`。

---

## 二、热插拔多穿戴 Device Node 联邦与仲裁架构

系统原生支持**多台穿戴设备同时连接**（如 AI 耳机 + AI 吊坠双连，或未来增加智能眼镜/手表），每台设备抽象为一个标准 **`DeviceNode`（`role: node`）**，由宿主纯 Java 领域层 **`DeviceNodeFederation`** 统一仲裁主输入/输出/视觉/控制路由：

```mermaid
flowchart TB
    subgraph NODES["并发在线的热插拔 Device Nodes (role: node)"]
        N1["AI 吊坠 Node\n(私有 AV 音频 + 视觉流 + 拍照/滑盖)"]
        N2["HS 耳机 Node\n(BT 通信音频 + 电量/ANC/开关)"]
        N3["WY 耳机 Node\n(BT 通信音频 + 电量/信息)"]
        N4["手机本地 Node\n(本地麦/扬声器 + 日程/通知/搜索)"]
    end

    subgraph FED["宿主纯 Java 领域层: DeviceNodeFederation (:app/domain/ai/session)"]
        Reg["节点注册表 (按 nodeId 唯一索引 / 能力哈希去重同步)"]
        Arb["三通道主节点仲裁 FSM\nprimaryAudioNode | primaryVisionNode | primaryControlNode"]
        Router["SessionOrchestrator (纯 Java 状态机)\n统一管理 Call / Ambient / SingleTurn / Pause / 退页降级 / 跨节点无缝切换"]
    end

    subgraph PROV["极薄适配网关层 (:app/provider/biz_agent/* — 零状态机 / 零持久化)"]
        P_RT["realtime/ (RealtimeChannelAdapter)"]
        P_CHAT["chat/ (TextChatAdapter)"]
        P_NODE["node/ (DeviceNodeBridgeAdapter + MediaStreamAdapter)"]
        P_GOV["governance/ (HitlApprovalAdapter + ActivityAdapter + MemoryAdapter)"]
        P_CAT["catalog/ (ModelPoolAdapter + CatalogAdapter)"]
        P_RUN["runtime/ (YoAgentPlatformHolder)"]
    end

    N1 & N2 & N3 & N4 --> Reg
    Reg --> Arb --> Router
    Router --> PROV
```

### 多节点主设备仲裁状态机（`PrimaryNodeArbiter`）

```mermaid
stateDiagram-v2
    [*] --> PHONE_ONLY : 无外设连接 (audio=local_phone, vision=none)

    PHONE_ONLY --> SINGLE_NODE : 任意穿戴节点连接 (按能力自动挂载 audio/vision)
    SINGLE_NODE --> DUAL_OR_MULTI : 第二台节点连接 (如耳机 + 吊坠同时在线)

    DUAL_OR_MULTI --> DUAL_OR_MULTI : 确定性默认策略:\n1. 音频: 用户显式选择 > 正在主动说话/触发节点 > BT 通信耳机 > 私有流穿戴 > 手机\n2. 视觉: 唯一/最新激活视觉流的节点\n3. 工具: 全在线节点工具并集并行可见 (ep__<nodeId>__* 命名空间隔离)

    DUAL_OR_MULTI --> SINGLE_NODE : 一台节点断开 -> 若为主音频/主视觉则无感回切至剩余节点 (同步停止旧节点流)
    SINGLE_NODE --> PHONE_ONLY : 唯一外设断开 -> 回切手机本地麦或按策略结束会话
```

---

## 三、宿主 `:app` 清晰分层、单一音频焦点与保活规范

### 3.1 `:app/provider/biz_agent/` 职责拆分（薄适配铁律）

按 `architecture-rules.md` 规范拆分为 6 个单职责子包，**零状态机枚举、零持久化写副作用、零跨 provider 目录引用**：

| 子目录 | 职责 | 禁止项 |
|---|---|---|
| `runtime/` | 持有唯一 `YoAgentPlatform` 生命周期、`YoBotAgentPlugin` 装配、ACP 缝挂载 | 禁止编排会话业务策略 |
| `realtime/` | `RealtimeChannelApi` / `SessionSignal` 双向类型翻译与快照映射 | 禁止持有 `SessionOwnership` 等可变状态机 |
| `chat/` | `ConversationApi` / `RunApi` 到 `AgentTextChatPort` 的薄翻译（路由至 `agent.yobot`） | 禁止硬编码异构 Agent ID |
| `node/` | `DeviceNode` 到 `ToolPort` / `SkillSource(HOST_DYNAMIC_NODE)` / `MediaInputSource` 适配（按能力哈希增量同步） | 禁止在 VAD/按键事件里重复注册工具 |
| `governance/` | 暴露 `PendingApproval`（HITL）、`MemoryApi`（记忆工作台）、`McpApi`、`SkillApi`、`ProactivityApi` 与 Activity View | 禁止吞掉结构化错误码或透传英文 detail |
| `catalog/` | 将 `AiSettings` + 凭据投影为 5 槽 `ModelPoolPort`（含 `DEFAULT_EMBEDDING` / `DEFAULT_FAST_UTILITY` / `DEFAULT_REASONER`） | 禁止在 `setPerAgentBinding` 中篡改全局配置 |

### 3.2 单一所有权 Android 音频焦点与前台保活

1. **全进程唯一 `AudioFocusRequest` 所有权**：
   - `AndroidAudioRouter` 统一接管语音通信焦点（`USAGE_VOICE_COMMUNICATION` / `AUDIOFOCUS_GAIN_TRANSIENT`）与音量监听分发（多监听者安全列表）；
   - `YoAgentPlatform` 内置 `AndroidAudioFocusGuard` 改为可插拔 `AudioFocusPort`，由宿主注入 `AndroidAudioRouter` 的焦点事件转发，**彻底杜绝同进程双 `AudioFocusRequest` 互抢自毁**。
2. **精确 FGS 类型与通知更新**：
   - 仅当 `AudioStreamDescriptor.isLocalMicrophone() == true` 且具备 `RECORD_AUDIO` 权限时叠加 `FOREGROUND_SERVICE_TYPE_MICROPHONE`；
   - 仅当实际存在已连接蓝牙外设节点时叠加 `FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE`；
   - 服务运行期文案刷新统一走 **`NotificationManager.notify()`**（避免后台重复调 `startForegroundService()`）；
   - 服务 `onDestroy()` / `stopSelf()` 同步回调 `AndroidKeepAliveHost` 清理租约表，并使用应用品牌图标、本地化文案与回跳 `PendingIntent`。
3. **非破坏性播放时长查询**：`AndroidAudioPlayback` 拆出只读 `currentPlayedDurationMs()` 供 `truncateItem` 重复安全读取，独立于回合结束时的 `resetPlaybackTracker()`。
4. **线程安全端点订阅**：`RecordAgentEndpoint` 使用单把 `listenerLock` 原子执行订阅集合变更与底层 `client.setAiAudioStreamListener(...)` 切换。

---

## 四、前端完整投影状态机（GGEC Bot 7 态视觉）

由纯无状态函数 `BotPresentationMapper` 按严格确定性优先级单向投影，消除重复逻辑与状态错位：

```mermaid
stateDiagram-v2
    [*] --> SLEEPING : 无活跃会话且无错误

    SLEEPING --> ERROR : lastError != null 且会话已终止
    SLEEPING --> CONNECTING : transportState in (CONNECTING, RECONNECTING)

    CONNECTING --> PAUSED : sessionPhase == PAUSED
    CONNECTING --> SPEAKING : transportState == CONNECTED 且 turnState == SPEAKING
    CONNECTING --> THINKING : transportState == CONNECTED 且 turnState == THINKING
    CONNECTING --> LISTENING : transportState == CONNECTED 且 (holding 或 userSpeaking 或 INTERACTIVE_CALL+OPEN)
    CONNECTING --> OBSERVING : transportState == CONNECTED 且 AMBIENT_COMPANION+IDLE

    LISTENING --> THINKING : 用户说完进入推理 (附 activeToolName 胶囊)
    THINKING --> SPEAKING : 开始语音播报 (实时字幕)
    SPEAKING --> LISTENING : 播报排空回到自由对话
    SPEAKING --> OBSERVING : 播报排空回到静默陪伴

    PAUSED --> CONNECTING : 恢复陪伴 (已休眠触发重连)
    PAUSED --> LISTENING : 90s 热保温内秒级恢复

    note right of PAUSED
        严格优先级 (高 -> 低):
        1. ERROR
        2. CONNECTING / RECONNECTING
        3. PAUSED (独立于 MUTED!)
        4. SPEAKING
        5. THINKING
        6. LISTENING (含 HOLDING)
        7. OBSERVING
        8. SLEEPING
        说明: MUTED 仅作为独立麦克风角标叠加展示, 不覆盖 PAUSED 或正在 SPEAKING
    end note
```

- **ViewModel 洁净契约**：`AiCallViewModel` 与 `AiChatViewModel` 不维护重复半份会话状态、不直接持有 `R.string.*` 或可变编辑草稿字段（草稿与临时态全入 `UiState`）；计时器基于单调时间戳差值计算并在 `PAUSED` 态自动冻结。
- **完整业务闭环入口**：`:app` 显式暴露 **HITL 审批弹窗/耳机确认**、**Memory Workbench（Living Profile / 双时态事实 / 遗忘 / 导出）**、**Activity View 时间线**、**MCP Server 管理**与 **Skill 库管理**。

---

## 五、预留 ACP（Agent Client Protocol）协议缝

为支持未来将同一套 UI/穿戴节点平滑连接至云端托管 Harness 或桌面伴侣端，在 Host 与 Harness 边界预留标准 JSON-RPC 2.0 **ACP** 契约（默认运行同进程 `InProcessAcpTransport`）：

| ACP 方法方向 | 方法名 | 语义映射 |
|---|---|---|
| Host → Harness | `session/new` / `session/load` / `session/prompt` / `session/cancel` | 对应 `RunApi` / `ConversationApi` 会话创建、恢复、提交与打断 |
| Harness → Host | `session/update` | 增量流式事件（文本/思考/工具状态/视觉态/Belief 变更） |
| Harness → Host | `session/request_permission` | 映射 Sentinel HITL 审批请求（支持返回 `ALLOW_ONCE`/`ALLOW_SESSION`/`DENY_ONCE`/`DENY_ALWAYS` 及修订参数） |
| Harness → Host | `node/invoke` | 标准远端 Device Node 工具调用（解耦端侧硬件能力与远程算力） |
