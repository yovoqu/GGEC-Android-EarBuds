# 08 实时媒体、感知与唤醒引擎（Realtime, Media & Wakeup）

> **所属层**：L1 YoAgent Harness（`com.yovo.biz_agent.internal.kernel.realtime`）  
> **设计原则**：快媒体面与慢认知面物理隔离 · 三层极简正交 FSM · `turnEpoch` 原子打断防倒灌 · 统一 `MediaPerceptionHub` · 领域无关语义仲裁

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

### 2.3 Layer 3：实时回合双正交引擎（`AgentTurnState` 3 态 × `AudioGateState` 4 态）

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> THINKING : ActivityEnd / ServerVAD 断句 / SendContent / ResponseCreated
    THINKING --> SPEAKING : 收到首包 audio_delta (且 turnEpoch 匹配当前活跃代际)
    THINKING --> THINKING : onToolCall (登记 inFlightToolCallIds; 忽略触发工具的首个 response_done)
    THINKING --> IDLE : response_done(纯文本或 stay_silent) / atomic interrupt() / watchdog 超时
    SPEAKING --> THINKING : 播报中途触发 tool_call
    SPEAKING --> IDLE : response_done 且本地播放缓冲排空 / atomic interrupt()
```

| 优先级 | `AudioGateState` | 触发条件 | 物理行为 |
|---|---|---|---|
| 1 | `MUTED` | `SetMuted(true)` / `SessionPhase == PAUSED` / 丢失音频焦点（仅限 `isLocalMicrophone == true`） | 阻断全部上行音频 |
| 2 | `HOLDING` | `ActivityStart(turnToken)` 激活中 | 强制开闸推流（未连则进 `PreConnectAudioBuffer`），豁免门控 |
| 3 | `GATED` | `SINGLE_TURN_QA` / `TOUCH_TO_TALK` 非按住态 / `HALF_DUPLEX` 或无硬件 AEC 下助手 `THINKING/SPEAKING` | 闭合上行防回声自激；允许 `Interrupt()` / `ActivityStart` 强制抢麦 |
| 4 | `OPEN` | `RUNNING` 且不满足以上闭麦条件 | 自由收音（按需叠加 `EnergySpeechGate`） |

### 2.4 `turnEpoch` 单调代际原子打断机制

每次执行 `interrupt()` 时执行以下严格原子序列：
1. `long nextEpoch = ++activeTurnEpoch;`（所有在途音频/字幕回调与在途工具回调均捕获创建时的 `epoch`）；
2. 凡 `frame.epoch != activeTurnEpoch` 的迟到 `onAudioDelta` / `onAssistantTranscriptDelta` / `ToolOutcome` **一律就地丢弃**，杜绝倒灌回 `SPEAKING`；
3. 调用 `toolPort.cancelPendingForRun(activeTurnRunId)` 主动取消在途工具与挂起 HITL 票据；
4. 计算当前真实已播放时长 `playedMs`（非破坏性读取 `readPlayedDurationMs()`），向远端发送 `cancelResponse` + `truncateItem(itemId, playedMs)`；
5. 清空本地 `AudioOutputSink` 缓冲、取消 Watchdog、迁移回 `IDLE`。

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
