# 08 实时媒体、感知与唤醒引擎（Realtime, Media & Wakeup）

> **所属层**：L1 YoAgent Harness（`com.yovo.biz_agent.internal.kernel.realtime`）  
> **设计原则**：快媒体面与慢认知面物理隔离 · 三层极简正交 FSM · `REALTIME` 与 `LIVE` 双协议栈显式隔离适配 · `turnEpoch` 原子打断防倒灌 · 统一 `MediaPerceptionHub` · 领域无关语义仲裁

---

## 一、快慢平面物理隔离架构图

实时语音、穿戴环境音视频流与唤醒检测对延迟极其敏感（毫秒级响应），因此与重型工具调用、记忆巩固和 System 2 深度推理在架构上实施严格隔离：

```mermaid
flowchart TB
    subgraph FAST["快媒体与实时控制面 (毫秒级 · ActorLane + 专用音频采集/回放线程)"]
        direction TB
        Wake["WakeupEngine\n(仅 STANDBY 态生效 / 分设备独立电平表 / 原子抢占防双触发)"]
        Pipe["AudioUplinkPipeline\n(抗混叠重采样 + EnergySpeechGate + 显式 bypass 缓冲刷出)"]
        PreRoll["PreRollAudioRingBuffer (固定帧容量 FIFO, 按字节上限逐帧淘汰)"]

        subgraph FSM3["三层正交实时状态机 (Thread-Safe 不可变快照投影)"]
            L1["Layer 1: LogicalSessionController\n(STANDBY | RUNNING | PAUSED + 90s 热保温计时)"]
            L2["Layer 2: TransportChannelFsm\n(DISCONNECTED | CONNECTING | CONNECTED | RECONNECTING)\nGoAway 回合边界优雅换轨 + resumptionHandle"]
            L3["Layer 3: TurnEngine\nAgentTurnState (IDLE | THINKING | SPEAKING)\nx AudioGateState (OPEN | HOLDING | GATED | MUTED)"]
        end

        Epoch["turnEpoch 单调代际守卫\n原子 interrupt(): 递增 epoch / 取消在途工具 / 精确 truncateItem / 清播报队列"]
        Hub["MediaPerceptionHub + MediaProcessor SPI\n(O(1) 背压覆盖 / 退出必刷出 / MCP perception://media/latest/*)"]
        Arb["AmbientCoreArbiter (通用引擎 + AmbientPolicySpi 注入关键词与策略)"]
    end

    subgraph SLOW["慢认知与治理面 (统一复用 Harness 核心引擎)"]
        ToolPort["05 ToolPort (ToolEngineImpl)\nSchema 校验 / 熔断 / HITL / 取消 / Spill"]
        CtxPort["02 ContextPort (真实查询记忆检索 + L1/L2 技能)"]
        MemPort["03 MemoryPort (情景增量沉淀 + 跨通道连续)"]
        Dual["01 DualBrainCoordinator (System 2 深度推理)"]
    end

    Pipe --> PreRoll --> Wake
    Pipe --> L3
    Hub --> L2
    L1 --> L2 --> L3
    L3 --> Epoch
    L3 --> Arb
    L3 -.工具调用经统一治理.-> ToolPort
    L2 -.建连与热切装配.-> CtxPort
    L1 -.增量落盘.-> MemPort
    Arb -.复杂请求升级.-> Dual
```

---

## 二、三层正交实时状态机与原子不变量

### 2.1 Layer 1：逻辑会话层（`SessionPhase` — 3 态）

```mermaid
stateDiagram-v2
    [*] --> STANDBY
    STANDBY --> RUNNING : open(request) (同步检查 ChannelArbiter: 支持 HotSwap / PreemptAndSuspend / RejectBusy)
    RUNNING --> PAUSED : SetPaused(true) -> 停麦 + 停媒体上行 + 停播 + 启动 90s 热保温
    PAUSED --> RUNNING : SetPaused(false) -> 90s 内瞬时恢复; 已休眠且在线则凭 resumptionHandle 重连并刷出 queuedSendContents
    RUNNING --> STANDBY : close() / 单轮播空自动回收 / 致命错误 (完整释放 keepAlivePort + 音频 + 媒体源)
    PAUSED --> STANDBY : close() / 全局关闭
```

### 2.2 Layer 2：物理通道层（`TransportState` — 4 态）

```mermaid
stateDiagram-v2
    [*] --> DISCONNECTED
    DISCONNECTED --> CONNECTING : connect(modelRef, resumptionHandle?)
    CONNECTING --> CONNECTED : onOpened (若存在 pendingSendContents 则立即按序发送)
    CONNECTING --> RECONNECTING : 可重试错误 / 握手超时 (25s)
    CONNECTING --> DISCONNECTED : close() / 致命错误 / Pause 休眠

    CONNECTED --> DRAINING_FOR_HANDOFF : 收到 GoAway(timeLeftMs) -> 等待当前播报结束或剩余时间阈值(如 2s)
    DRAINING_FOR_HANDOFF --> CONNECTING : 重置 TurnEngine 临时在途态 -> 持最新 resumptionHandle 换轨建连
    CONNECTED --> CONNECTING : SwitchModel 热切换
    CONNECTED --> RECONNECTING : 意外断连 / 断网恢复
    CONNECTED --> DISCONNECTED : close() / 单轮回收 / Pause 90s 热保温超时休眠

    RECONNECTING --> CONNECTING : 退避定时器到期 (1s -> 2s -> 4s -> 8s) 且 networkAvailable=true
    RECONNECTING --> DISCONNECTED : close() / 重试耗尽 / Pause 休眠
```

### 2.3 Layer 3：实时回合双正交引擎与结构化中间态（`AgentTurnState` × `TurnActivityStage` × `AudioGateState`）

对外保留 3 态粗粒度回合主轴 `AgentTurnState`（`IDLE / THINKING / SPEAKING`，确保半双工音频门控与全通道基础不变量稳定），同时通过不可变 `SessionActivitySnapshot` 暴露细粒度强类型中间态，彻底消除下游对工具名字符串硬匹配与黑盒等待：

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> LISTENING : ActivityStart / ServerVAD 检测到用户开口
    LISTENING --> UPLOADING_MEDIA : 附带穿戴/手机图片或文档帧压缩上行
    UPLOADING_MEDIA --> TRANSCRIBING : 媒体上行完成 / 音频提交确认
    LISTENING --> TRANSCRIBING : ActivityEnd / ServerVAD 断句提交
    TRANSCRIBING --> ARBITRATING : 静默陪伴态触发 AmbientObservationController 语义仲裁
    ARBITRATING --> IDLE : 判定为环境噪音/非面向助手 -> 静默丢弃
    ARBITRATING --> THINKING_FAST : 仲裁放行 Promote
    TRANSCRIBING --> THINKING_FAST : 交互态进入 System 1 快速生成
    THINKING_FAST --> EXECUTING_TOOL : 触发工具调用 (挂起 generationWatchdog, 暴露 ActiveToolExecution)
    EXECUTING_TOOL --> AWAITING_APPROVAL : 命中 Sentinel HITL 挂起 (绑定 session.pendingApproval)
    AWAITING_APPROVAL --> EXECUTING_TOOL : 用户批准继续执行
    AWAITING_APPROVAL --> THINKING_FAST : 用户拒绝/超时 -> 注入结果重规划
    EXECUTING_TOOL --> DELEGATING : 升级 System 2 / 子代理委派
    EXECUTING_TOOL --> HANDING_OFF : 触发插件或通道热切换
    EXECUTING_TOOL --> THINKING_FAST : 全部在途工具回写 -> 恢复 generationWatchdog
    DELEGATING --> THINKING_FAST : 委派受理 -> System 1 简短口头确认
    THINKING_FAST --> SPEAKING : 收到首包有效 audio_delta (turnEpoch 校验通过)
    SPEAKING --> DRAINING_PLAYBACK : 服务端 response_done -> 本地 AudioTrack 硬件队列排空
    DRAINING_PLAYBACK --> IDLE : 排空完成 -> 自动检查并投递 System2DeliveryQueue 待播洞见
    THINKING_FAST --> IDLE : 纯文本/stay_silent/原子 interrupt/看门狗过期
    SPEAKING --> IDLE : 原子 interrupt()
```

### 2.4 实时内核高内聚协作者拆分

实时引擎由 6 个单职责协作者组装，杜绝单类膨胀与共享可变黑板：

| 协作者 | 唯一所有权 | 核心职责 |
|---|---|---|
| **`LogicalSessionController`** | `SessionPhase` + `resumptionHandle` + 90s 热保温定时器 | 逻辑会话生命周期与暂停/休眠恢复 |
| **`TransportChannelFsm`** | `TransportState` + 断网挂起 + GoAway 换轨排空 + 单轮排空关闭标记 | 物理通道建连、指数退避重连与回合边界无缝换轨 |
| **`TurnEngine`** | `AgentTurnState` + `TurnActivityStage` + `AudioGateState` + `UplinkInputState` + 工具感知 Watchdog | 回合生命周期推进、媒体传输状态记录、工具/审批期间挂起生成看门狗 |
| **`ActiveResponseLedger`** | 不可变 `ActiveResponse(epoch, responseId, itemId, contentIndex, disposition)` + 有界时间/回合过期围栏 | 响应代际围栏、精确处置语义（`ACTIVE/SUPPRESSED_AMBIENT/SILENCED_BY_TOOL/CANCELLED_BY_USER/CANCELLED_BY_PAUSE/EXPIRED_WATCHDOG`）与防误杀孤儿回收 |
| **`AmbientObservationController`** | 环境暂存缓冲 + 按 `itemId` 并发仲裁队列 + 有界 LRU 抑制集 + `AmbientTurnPhase` | 静默陪伴语义仲裁、协议自适应清理与单点主动发言配额扣减 |
| **`RealtimeToolBridge`** | `Map<callId, ActiveToolExecution>` + HITL 会话审批绑定 + 异步后台工具/System 2 登记 | 统一经 `ToolPort` 执行工具、输出 `ToolCategory/ToolExecutionClass/ToolOrigin` 强类型活动进度、将异步工具同步写入 `WorkingBeliefState` |

| 优先级 | `AudioGateState` | 触发条件 | 物理行为 |
|---|---|---|---|
| 1 | `MUTED` | `SetMuted(true)` / `SessionPhase == PAUSED` / 丢失音频焦点（仅限 `isLocalMicrophone == true`） | 阻断全部上行音频 |
| 2 | `HOLDING` | `ActivityStart(turnToken)` 激活中 | 强制开闸推流（未连则进 `PreConnectAudioBuffer`），豁免门控 |
| 3 | `GATED` | `SINGLE_TURN_QA` / `TOUCH_TO_TALK` 非按住态 / `HALF_DUPLEX` 或无硬件 AEC 下助手 `THINKING/SPEAKING` | 闭合上行防回声自激；允许 `Interrupt()` / `ActivityStart` 强制抢麦 |
| 4 | `OPEN` | `RUNNING` 且不满足以上闭麦条件 | 自由收音（按需叠加 `EnergySpeechGate`） |

### 2.5 `turnEpoch` 单调代际原子打断机制

每次执行 `interrupt()` 时执行以下严格原子序列：
1. `long nextEpoch = ++activeTurnEpoch;`（所有在途音频/字幕回调与在途工具回调均捕获创建时的 `epoch`）；
2. 凡 `frame.epoch != activeTurnEpoch` 的迟到 `onAudioDelta` / `onAssistantTranscriptDelta` / `ToolOutcome` **一律就地丢弃**，杜绝倒灌回 `SPEAKING`；
3. 调用 `toolPort.cancelPendingForRun(activeTurnRunId)` 主动取消在途工具与挂起 HITL 票据；
4. 计算当前真实已播放时长 `playedMs`（非破坏性读取 `readPlayedDurationMs()`），向远端发送 `cancelResponse` + `truncateItem(itemId, playedMs)`；
5. 清空本地 `AudioOutputSink` 缓冲、取消 Watchdog、迁移回 `IDLE`。

### 2.6 `TURN_BASED_REALTIME` 与 `FULL_DUPLEX_LIVE` 双协议栈能力适配与解耦委派闭环

实时内核通过 `ModelCapability`（`NATIVE_FULL_DUPLEX` / `CLIENT_DELEGATION` / `LIVE_CONTEXT_INJECTION`）与底层协议能力画像（`YoRealtimeCapabilities`）自动适配两类截然不同的双向流式语音架构，绝不通过模型名称字符串猜测协议行为：

| 维度 | `TURN_BASED_REALTIME`（OpenAI Realtime GA/Beta · Qwen Omni Realtime · Gemini Live） | `FULL_DUPLEX_LIVE`（OpenAI GPT-Live `/v1/live/sessions`） |
|---|---|---|
| **轮次与断句控制** | 显式客户端/服务端 VAD、PTT `ActivityStart/End`、显式 `ResponseCreated/ResponseDone` 与 `cancelResponse/truncateItem` | 模型原生连续全双工对话流（`speech_eagerness` 随模式动态映射 `AMBIENT→low / INTERACTIVE→medium / MANUAL_COMMIT→high`），通过 `mute/unmute` 控制采音门控，手动 `Interrupt` 启用本地有界尾音丢弃围栏（`LIVE_INTERRUPT_SUPPRESS_WINDOW_MS`，新用户发言立即清除） |
| **后端工具与慢脑协同** | 实时通道内原生 Function Calling（经 `RealtimeToolBridge` → `ToolPort` / `DualBrainCoordinator`） | 经 `RealtimeDelegationPort` → `HarnessDelegationBridge` 接管 `session.delegation.created`（`target="client"`），投递至完整 `RunCoordinator / ReasoningLoop`（全量启用 Tool / Policy / HITL / Memory / Skill / MCP），建连指令自动注入可委派能力目录 |
| **上下文与进度回注** | `conversation.item.create` + `response.create` | 严格区分三种 Live 原语（L0 协议层硬限制 ≤480 估算 tokens 并显式序列化 `"delegation_id": null` 或具体 ID）：① `session.thinking.append`（委派即时静默确认、工具执行进度、重连历史静默摘要）；② `session.commentary.append`（HITL 审批语音引导、委派最终结论、System 2 洞见播报）；③ `session.instructions.append`（运行期模式切换与工具目录增量更新） |
| **多模态视觉输入** | 经 `MediaPerceptionHub` 按背压节流发送视觉帧 | 非视觉通道不发送静音 primer 与裸图帧；最新视觉帧保留在 `MediaPerceptionPort`，触发客户端委派时由 `HarnessDelegationBridge` 自动路由至具备 `VISION_IMAGE + TOOL_CALLING` 能力的慢脑模型联合理解并口语回传 |
| **转写与用量遥测隔离** | `response.done` 统一携带回合终结与用量 | `session.output_transcript.done` 映射为独立 `AssistantTranscriptDone`，`session.usage.updated` 映射为独立 `UsageUpdated`，均不中断在途音频流播报 |

```mermaid
sequenceDiagram
    participant User as 用户语音 / 挂件相机
    participant Live as System 1: FULL_DUPLEX_LIVE
    participant RT as RealtimeInboundRouter
    participant Bridge as HarnessDelegationBridge (RealtimeDelegationPort)
    participant Harness as Agent Harness (RunCoordinator + Tool + Policy + Vision)

    User->>RT: 相机帧写入 MediaPerceptionPort (非视觉通道不裸发)
    User->>Live: 语音提问 (含控制设备/查记忆/看图需求)
    Live-->>RT: session.delegation.created (delegation_id, target=client)
    RT->>Live: session.thinking.append("Backend accepted...", delegation_id)
    RT->>Bridge: execute(recentTranscripts + latestVisualFrame + delegatableTools)
    Bridge->>Harness: submitRun(ephemeralSession, multimodal Reasoner, full Tool/Policy)
    Harness-->>Bridge: RunEvent.ToolBatchStarted
    Bridge-->>RT: onSilentProgress -> session.thinking.append(toolName, delegation_id)
    opt 命中 TIER_2 HITL 工具
        Harness-->>Bridge: RunEvent.ApprovalRequested
        Bridge-->>RT: onApprovalPrompt -> session.commentary.append("请先在屏幕确认...", delegation_id)
        User->>Harness: 审批放行 (resolveApproval)
    end
    Harness-->>Bridge: RunResult.COMPLETED (精炼口语结论)
    Bridge-->>RT: onCompleted -> session.commentary.append(result, delegation_id)
    Live->>User: 自然全双工口语播报结果
```

---

## 三、媒体感知处理器状态机与环境语义仲裁

### 3.1 `MediaPerceptionHub` 自适应处理器 FSM

```mermaid
stateDiagram-v2
    [*] --> DETACHED
    DETACHED --> ACTIVE_WARMUP : attachSource() (injectedCount = 0)
    ACTIVE_WARMUP --> ACTIVE_WARMUP : interval >= warmupIntervalMs (3s) -> emit()
    ACTIVE_WARMUP --> ACTIVE_STEADY : injectedCount >= warmupFrameCount (15)
    ACTIVE_STEADY --> ACTIVE_STEADY : interval >= steadyIntervalMs (8s) -> emit()

    ACTIVE_WARMUP --> PAUSED_BACKPRESSURE : assistantSpeaking 或 userCapturing
    ACTIVE_STEADY --> PAUSED_BACKPRESSURE : assistantSpeaking 或 userCapturing
    LOW_POWER --> PAUSED_BACKPRESSURE : assistantSpeaking 或 userCapturing

    PAUSED_BACKPRESSURE --> PAUSED_BACKPRESSURE : 新帧仅 O(1) 覆盖 pendingFrame
    PAUSED_BACKPRESSURE --> ACTIVE_WARMUP : 背压解除 -> 若存在 pendingFrame 则立即可靠刷出!
    PAUSED_BACKPRESSURE --> ACTIVE_STEADY : 背压解除 -> 若存在 pendingFrame 则立即可靠刷出!
    PAUSED_BACKPRESSURE --> LOW_POWER : 背压解除且低功耗态

    ACTIVE_WARMUP --> LOW_POWER : lowPower = true
    ACTIVE_STEADY --> LOW_POWER : lowPower = true
    LOW_POWER --> LOW_POWER : interval >= lowPowerIntervalMs (15s) -> emit()
    LOW_POWER --> ACTIVE_STEADY : lowPower = false

    ACTIVE_WARMUP --> MODEL_UNSUPPORTED : 模型不支持对应模态 (仍更新本地 MCP Resource 缓存)
    ACTIVE_STEADY --> MODEL_UNSUPPORTED : 模型不支持对应模态
    MODEL_UNSUPPORTED --> ACTIVE_STEADY : 恢复支持

    ACTIVE_WARMUP --> DETACHED : detachSource() / detachAll()
    ACTIVE_STEADY --> DETACHED : detachSource() / detachAll()
    PAUSED_BACKPRESSURE --> DETACHED : detachSource() / detachAll()
    LOW_POWER --> DETACHED : detachSource() / detachAll()
    MODEL_UNSUPPORTED --> DETACHED : detachSource() / detachAll()
```

### 3.2 `AmbientCoreArbiter`（领域无关双阶语义仲裁）

- **策略外部注入（`AmbientPolicySpi`）**：唤醒词列表、直达指令特征与静默判定提示词全部由 L2 PA 或宿主通过 `AmbientPolicySpi` 注入，内核保持 100% 领域无关。
- **并发防误杀队列**：多条转写短时间连续到达时按 `itemId` 入队评估，低置信噪音不会取消正在进行的有效请求仲裁。
- **Stage B 硬超时**：`DEFAULT_FAST_UTILITY` 语义判定强制配备超时（默认 1,500ms），超时默认安全丢弃（不打扰用户）。
- **协议自适应清理与 Promote**：
  - 协议支持 `DeleteItem` 时发送远端删除；不支持时仅记录本地语义隔离标记，不反复发送无效指令；
  - `!supportsManualTurnControl()` 通道 Promote 时仅触发 `createResponse(directive)`（严禁重复 `sendText` 注入已在音频上下文中的语音）。

---

## 四、四平面 `SessionSignal` 与关键契约

| 平面 | 原语 (`SessionSignal`) | 语义保证 |
|---|---|---|
| **Plane A：媒体通道** | `AttachAudioStream` / `DetachAudioStream` / `AttachMediaSource` / `DetachMediaSource` / `SwitchAudioOutput` | 热切换输入输出源；视觉帧上行前检查门控状态，不无故注入静音音频 |
| **Plane B：用户活动与内容** | `ActivityStart(sourceId, turnToken, interruptIfSpeaking)` / `ActivityEnd(sourceId, turnToken, instructions, closeAfterReply)` / `ActivityCancel(sourceId, turnToken)` / `SendContent(sourceId, text)` | `turnToken` 防乱序；Pause 休眠重连期间到达的 `SendContent` 自动入 `pendingSendContents` 队，连上即发 |
| **Plane C：抢占与挂起** | `Interrupt()` / `SetMuted(muted)` / `SetPaused(paused)` | `Interrupt` 走 `turnEpoch` 原子打断；`SetPaused` 90s 热保温 + 离线检查 |
| **Plane D：热配置与环境** | `SwitchMode` / `SetDuplex` / `SwitchModel` / `AudioFocusChanged` / `PowerModeChanged` | 零断连热切模式、双工制式与模型 |

### 清晰的 `AudioStreamDescriptor`（消除语义混用）

```java
package com.yovo.biz_agent.model.media;

public record AudioStreamDescriptor(
    String streamId,
    int sampleRateHz,
    int channels,
    boolean isLocalMicrophone,   // 显式标识是否占用手机本地麦克风 (FGS 类型与焦点控制唯一依据)
    boolean vadEmbedded,         // 显式标识采集硬件是否内置物理/嵌入式 VAD
    boolean aecProvided,         // 显式标识链路是否提供硬件回声消除
    boolean hardwareGated        // 显式标识是否由物理按键门控采音
) {}
```

### 音频管道与跨线程可见性规范
1. **不可变状态快照发布**：`WakeupEngine` 与外部线程查询实时运行态统一读取 `volatile RealtimeRuntimeStateView` 不可变快照，严禁跨线程读取 `RealtimeSessionState` 内部可变字段。
2. **Pre-Roll FIFO 环形缓冲**：`PreRollAudioRingBuffer` 按固定小帧存入 `ArrayDeque<byte[]>`，仅在 `offer` 超出 `maxBytes` 时从队头逐帧弹出；读取时执行只读快照 `peekAll()` 而非破坏性 `drainAll()` 再整块塞回。
3. **分设备独立电平表与连续抗混叠重采样**：每个 `endpointId` 持有独立 `PcmLevelMeter`（`volatile` 快照输出）；`EnergySpeechGate` 在 `bypass` 切换帧时始终执行缓冲刷出；`PcmResampler` 维护跨帧相位累加器与简单低通滤波器，消除帧边界爆音。
4. **Wakeup 原子防双触发**：`Verdict.Accept` 当即置位 `AtomicBoolean openingSession = true` 锁定窗口，待会话真正启动或超时复位后释放。
5. **全局开关同步**：`GovernanceApi.setGlobalEnabled(false)` 立即广播至 `WakeupEngine`，使 `standbyStatus` 即时迁回 `DORMANT`。
