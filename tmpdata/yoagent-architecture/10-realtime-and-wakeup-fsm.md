# 模块 03：三层解耦实时状态机、离线唤醒路由与 GGEC Bot 表现层架构设计

> **包路径**：
> - **Agent 基座内核（纯 Java 21，零 UI/设备/产品概念）**：`com.yovo.biz_agent.model.session`、`com.yovo.biz_agent.model.wakeup`、`com.yovo.biz_agent.api`、`com.yovo.biz_agent.internal.kernel.realtime`、`com.yovo.biz_agent.internal.kernel.wakeup`
> - **App GGEC Bot 前端表现层（与内核严格单向解耦）**：`com.ggec.iot.domain.ai.bot`、`com.ggec.iot.provider.biz_agent`、`com.ggec.iot.ui.ai.*`

---

## 一、设计原则与业界标杆融合

本模块彻底抛弃旧版 16 态 `RealtimeTurnFsm`、7 态 `RealtimeChannelFsm`、5 态 `WakeupState` 及 6 套重叠投影枚举（总计 70+ 枚举值、双向 `syncDialogState` 回灌）的臃肿设计，吸收六大业界标杆的核心精华，收敛为 **“内核 3 层极简正交模型（仅 14 个纯运行事实枚举值） + 前端独立 GGEC Bot 7 态视觉投影”**：

| 标杆来源 | 吸收的架构精华 | 本模块落位 |
|---|---|---|
| **LiveKit Agents v1** (`AgentSession`) | `AgentState` 与用户输入闸门正交拆分；Turn Detection 为可插拔策略，不膨胀状态机 | `TurnEngine`（`AgentTurnState` 3 态 × `AudioGateState` 4 态） |
| **Google ADK** (`LiveRequestQueue`) & **OpenAI Agents SDK** | 4 平面原子控制原语：`ActivityStart/End/Cancel` + `SendContent` + 独立 `Interrupt` + `Media/Policy` | `SessionSignal` 四平面原语（彻底清除旧三套重复定义） |
| **xAI Grok Voice** (`resumption` + `conversation_id`) | 物理 WebSocket 与逻辑对话彻底解耦；暂停/断连后凭续传句柄无损恢复 | `LogicalSessionController`（`STANDBY`/`RUNNING`/`PAUSED`）× `TransportChannelFsm`（`resumptionHandle`） |
| **Google Gemini Live** (`SessionResumptionUpdate` + `GoAway`) | 物理长连接硬上限前 `GoAway` 预告触发无感重连换轨；热保温超时后优雅休眠断开 | `TransportChannelFsm` + `Pause` 90s 热保温窗口与自动休眠断开 |
| **Meta Muse** & **New Computer Dot** | 实时语音通道仅管低延迟听/说/打断，慢工具与长期记忆异步沉淀；会话跨断连/暂停永不失忆 | `inFlightToolCallIds` 保护 + `DualBrainCoordinator` 异步解耦 + 本地摘要回注 |
| **ChatGPT Voice / Gemini Live / Meta Ray-Ban Live AI** | Agent 运行内核与产品前端表现层彻底切开；前端明确区分 `Mute`（仅闭麦）与 `Pause`（暂停陪伴） | `:app` 独立 `BotVisualState`（7 态）+ 纯函数 `BotPresentationMapper` |

---

## 二、总体分层防火墙：Agent 内核态 vs GGEC Bot 表现态

```mermaid
flowchart TB
    subgraph KERNEL["防火墙内：:biz_agent 平台内核（纯运行事实 · 零 UI/产品/设备耦合）"]
        direction TB
        subgraph L1["层 1：逻辑会话层 LogicalSessionController (SessionPhase · 3态)"]
            LS1["STANDBY<br/>(未激活，WakeupRouter 仅在此态生效)"]
            LS2["RUNNING<br/>(进行中 · Mode: AMBIENT | DIALOG | QUICK_QUERY)"]
            LS3["PAUSED<br/>(暂停陪伴：零音视频发送/停播/禁主动发言，保留 sessionId + resumptionHandle)"]
            LS1 <--> LS2
            LS2 <--> LS3
            LS3 --> LS1
        end

        subgraph L2["层 2：物理通道层 TransportChannelFsm (TransportState · 4态)"]
            TC1["DISCONNECTED"] --> TC2["CONNECTING"] --> TC3["CONNECTED"]
            TC3 <--> TC4["RECONNECTING<br/>(断网退避 / GoAway 热换轨)"]
            TC3 --> TC1
        end

        subgraph L3["层 3：实时回合层 TurnEngine (3 × 4 极简正交态)"]
            direction LR
            AT["AgentTurnState (3态)<br/>IDLE | THINKING (+activeToolName) | SPEAKING (+drain)"]
            AG["AudioGateState (4态)<br/>OPEN | HOLDING (turnToken) | GATED | MUTED"]
        end

        subgraph HIDDEN["内核私有工程机制（严禁暴露为顶层 FSM 状态！）"]
            H1["PreConnectAudioBuffer (建连预缓冲)"]
            H2["Atomic interrupt() (取消生成+截断+清播报)"]
            H3["PlaybackDrainTracker (AudioTrack 排空追踪)"]
            H4["CommitGuard & inFlightToolCallIds (空缓冲/在途工具保护)"]
            H5["PauseWarmTimer (90s 热保温 -> 物理通道休眠)"]
        end
    end

    FW[["🔒 严格单向只读边界：AgentRuntimeSnapshot / AgentSessionSnapshot"]]

    subgraph APP["防火墙外：:app GGEC Bot 产品表现层（纯前端 UX 投影 · 零反向耦合）"]
        MAP["BotPresentationMapper (纯无状态函数)"]
        BV["BotVisualState (7 核心态 + ERROR)<br/>SLEEPING | CONNECTING | OBSERVING | LISTENING | THINKING | SPEAKING | PAUSED"]
        UI["全屏通话页 AiCallScreen & 全局悬浮球 AiAvatarOrbView"]
        MAP --> BV --> UI
    end

    L1 --> L2 --> L3
    L1 & L2 & L3 ==> FW ==> MAP
```

---

## 三、内核层 1：逻辑会话与离线唤醒路由（彻底消灭双头同步）

### 3.1 `SessionPhase`（3 态，单一真相源）

```mermaid
stateDiagram-v2
    [*] --> STANDBY
    STANDBY --> RUNNING : open(request) [来自 UI / 物理键 / 混合唤醒 / 陪伴流]
    RUNNING --> PAUSED : SetPaused(true)<br/>停麦 + 停媒体感知 + 停播 + 启动 90s 热保温计时
    PAUSED --> RUNNING : SetPaused(false)<br/>90s 内秒级恢复；已休眠则凭 resumptionHandle / 摘要自动热重连
    RUNNING --> STANDBY : close() / 单轮播空自动回收 / 致命错误(保留 lastError)
    PAUSED --> STANDBY : close() / 全局关闭
```

### 3.2 `WakeupRouter`（仅 `STANDBY` 态离线路由器，零状态回灌）

- `WakeupRouter` 彻底移除旧版 `WakeupState`（5 态）与 `syncDialogState(active, observing)` 双向回调。
- 仅暴露极简离线待命指示 **`WakeupStandbyStatus`**：`DORMANT`（未布防）/ `ARMED`（已布防低功耗待命）/ `VERIFYING`（L1 物理或能量 VAD 命中，L2 `WakeupDetector` 二次确认中）。
- 一旦会话进入 `RUNNING` 或 `PAUSED`，`WakeupRouter` 仅承担两项纯无状态职责：
  1. 物理按键触发的 `PHYSICAL_ONLY` 信号直接透传为 `SessionSignal.ActivityStart / ActivityEnd`（携带 `turnToken`）；
  2. 后台任务/例程发出的 `ProactiveEvent` 经 `ProactivityEngine`（冷却/小时预算/免打扰/是否用户正在交互）门控仲裁，决定放行注入或静默记入 Episodic Memory。

---

## 四、内核层 2：物理通道状态机（`TransportChannelFsm` · 4 态）

```mermaid
stateDiagram-v2
    [*] --> DISCONNECTED
    DISCONNECTED --> CONNECTING : connect(modelRef, resumptionHandle?)
    CONNECTING --> CONNECTED : onOpened(inRate, outRate, nativeFullDuplex)
    CONNECTING --> RECONNECTING : 可重试错误 / 握手超时(25s) / 网络恢复
    CONNECTING --> DISCONNECTED : close() / 致命错误 / Pause 休眠

    CONNECTED --> CONNECTING : SwitchModel / GoAway 主动换轨
    CONNECTED --> RECONNECTING : 意外断连(可重试) / 断网挂起待恢复
    CONNECTED --> DISCONNECTED : close() / 播空单轮回收 / Pause 热保温 90s 超时休眠

    RECONNECTING --> CONNECTING : 退避定时器到期(1s->2s->4s->8s) / 网络恢复
    RECONNECTING --> DISCONNECTED : close() / 重试耗尽 / Pause 休眠
```

### 4.1 Pause 热保温与长暂停续传策略（融合 Grok / Gemini Live / Dot）

| 阶段 | 逻辑态 (`SessionPhase`) | 物理态 (`TransportState`) | 上行音视频 Token 消耗 | 恢复体验 |
|---|---|---|---|---|
| 刚点 Pause（0 ~ 90s） | `PAUSED` | `CONNECTED`（静默热保温） | **0**（音频与媒体帧全部拦截） | **<50ms 瞬时恢复** |
| 长暂停（>90s 或收到 `GoAway`） | `PAUSED` | `DISCONNECTED`（优雅休眠断开） | **0**（零电量/零长连接占用） | 凭 `resumptionHandle`（Grok 30m / Gemini 1-2h）或本地摘要自动热重连，对话零断层 |

---

## 五、内核层 3：实时回合双正交引擎（`TurnEngine` · 3 × 4 态）

### 5.1 `AgentTurnState`（3 态：助手认知）

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> THINKING : ActivityEnd 提交 / ServerVAD 断句 / SendContent / 服务端 response_created
    THINKING --> SPEAKING : 收到首包 audio_delta
    THINKING --> THINKING : onToolCall (登记 inFlightToolCallIds + activeToolName；期间忽略首个 response_done)
    THINKING --> IDLE : response_done(纯文本或 stay_silent) / atomic interrupt() / watchdog 超时
    SPEAKING --> THINKING : 播报中途触发 mid-response tool_call
    SPEAKING --> IDLE : response_done 且本地 AudioTrack 硬件排空完成 / atomic interrupt()
```

### 5.2 `AudioGateState`（4 态：音频上行闸门，由规则确定性派生，绝不与 `AgentTurnState` 混杂）

| 优先级（高→低） | `AudioGateState` | 触发条件 | 实际物理行为 |
|---|---|---|---|
| 1 | **`MUTED`** | 用户主动 `SetMuted(true)` / `SessionPhase == PAUSED` / 系统丢失音频焦点 | 拦截全部上行音频；若仅用户静音（非 Pause），助手继续播完且媒体感知不中断 |
| 2 | **`HOLDING`** | `ActivityStart(turnToken)` 激活中（UI 按住说话 / 物理键长按） | 强制开闸推流（通道未连则写入 `PreConnectAudioBuffer`），豁免本地能量门控与半双工闭麦 |
| 3 | **`GATED`** | 以下任一成立：① `SINGLE_TURN_QA`（仅按住收音）；② `HALF_DUPLEX` 下助手处于 `THINKING/SPEAKING`；③ `FULL_DUPLEX` 但无硬件 AEC（如 `MEDIA_STREAM`）且助手处于 `THINKING/SPEAKING` | 闭合上行麦克风防自回声或防播报期插话；**仍允许 `Interrupt()` 或 `ActivityStart` 强制打断抢麦**；播报排空回 `IDLE` 后瞬间自动开闸 |
| 4 | **`OPEN`** | `SessionPhase == RUNNING` 且不满足上述闭麦条件 | 自由收音（`AMBIENT_COMPANION` 按需叠加本地能量门控；`FULL_DUPLEX + VOICE_COMMUNICATION` 播报期亦保持 `OPEN` 支持实时插话） |

---

## 六、四平面原子控制原语（`SessionSignal` — 零冗余、正交可组合）

全面对标 **LiveKit Agents v1 / Google ADK `LiveRequestQueue` / OpenAI Agents SDK / XiaoZhi ESP32**，彻底删除旧版 `InstantMessageSignal`、`BeginExplicitTurn`、`EndExplicitTurn`、`CommitTurn`、`SubmitText`：

| 平面 | 原语 (`SessionSignal`) | 语义说明 |
|---|---|---|
| **Plane A：媒体流通道** | `AttachAudioStream` / `DetachAudioStream`<br>`AttachMediaSource` / `DetachMediaSource`<br>`SwitchAudioOutput` | 动态热挂载/卸载音频流、泛化多模态媒体源与播报输出通道 |
| **Plane B：用户活动与内容** | `ActivityStart(sourceId, turnToken, interruptIfSpeaking)`<br>`ActivityEnd(sourceId, turnToken, instructionsOverride, closeAfterReply)`<br>`ActivityCancel(sourceId, turnToken)`<br>`SendContent(sourceId, text)` | 显式语音活动边界（UI 按住/物理键/手动断句，带 `turnToken` 防乱序与建连预缓冲）及结构化文本直投 |
| **Plane C：抢占与挂起控制** | `Interrupt()`<br>`SetMuted(muted)`<br>`SetPaused(paused)` | 独立原子打断（取消生成+截断+清本地播报）、仅闭麦静音、完整暂停/恢复陪伴 |
| **Plane D：运行期热配置** | `SwitchMode(mode, duplexOverride)`<br>`SetDuplex(duplex)`<br>`SwitchModel(modelRef)`<br>`AudioFocusChanged(focused)` / `PowerModeChanged(lowPower)` | 零断连热切换陪伴/通话模式、双工制式、模型路由、音频焦点与低功耗节流 |

---

## 七、`:app` GGEC Bot 产品表现层（与内核严格解耦）

GGEC Bot 的前端状态定义在 `:app` 领域层（`com.ggec.iot.domain.ai.bot`），经纯无状态函数 `BotPresentationMapper` 将内核 `AgentSessionSnapshot` 单向投影为人类直觉态，内核零感知：

| GGEC Bot 表现态 (`BotVisualState`) | 面向用户的产品语义 | 由内核纯事实单向投影规则 |
|---|---|---|
| **`SLEEPING`** | 静谧待命（无云端消耗） | 无活跃会话（或 `STANDBY` 且无错误） |
| **`CONNECTING`** | 连接/弱网重连脉冲 | `TransportState` 为 `CONNECTING` 或 `RECONNECTING`（非 `PAUSED`） |
| **`PAUSED`** | 暂停陪伴 / 静音灰态 | `SessionPhase == PAUSED` 或（`AgentTurnState == IDLE` 且 `AudioGateState == MUTED`） |
| **`OBSERVING`** | 主动陪伴静默观察（附视觉角标） | `RUNNING + CONNECTED + AMBIENT_COMPANION + IDLE + !HOLDING + !userSpeaking` |
| **`LISTENING`** | 正在聆听（声波律动） | `HOLDING` 或 `userSpeaking` 或 `RUNNING + CONNECTED + INTERACTIVE_CALL + IDLE + OPEN` |
| **`THINKING`** | 思考 / 执行工具（附 `activeToolName` 轻胶囊） | `AgentTurnState == THINKING` |
| **`SPEAKING`** | 语音播报（声波 + 实时字幕） | `AgentTurnState == SPEAKING` |
| **`ERROR`** | 真实异常提示与一键恢复 | `error != null` 且会话已终止 |

---

## 八、关键并发与边界保护不变量（全部收敛于内核内部）

1. **回合令牌防乱序（`turnToken`）**：`ActivityEnd` / `ActivityCancel` 必须匹配当前 `TurnEngine.activeTurnToken()`，旧回合延迟到达的停止包直接丢弃。
2. **工具在途保护（`inFlightToolCallIds`）**：工具调用后紧随的 `response.done` 仅代表工具请求发出，内核保持 `AgentTurnState.THINKING`（附 `activeToolName`）直至全部在途工具回写，严禁提前回落 `IDLE` 或关闭单轮会话。
3. **成对提交空缓冲容错（`awaitingPairedResponseAfterCommit`）**：Server-VAD 模式下紧随 `ActivityEnd` 发送 `commitAudio() + createResponse()` 时，若服务端因静默裁剪报 `buffer too small`，维持 `THINKING` 等待在途 `response.created`，绝不被 `ProactivityEngine` 误判取消。
4. **播报排空受保护（`PlaybackDrainTracker`）**：本地 `AudioTrack` 硬件缓冲排空前保持 `AgentTurnState.SPEAKING`（维持半双工/无 AEC 闭麦且不提前关闭单轮通道），排空后自动回归 `IDLE` 并通知 `MediaPerceptionPort.onAssistantSpeakingChanged(false)`。
5. **原子打断零残留（`atomic interrupt()`）**：一步完成取消在途工具集合、发送 `cancelResponse` + `truncateItem(playedMs)`、清空本地 `AudioOutputSink`、取消所有代际 Watchdog、立即迁回 `IDLE`。
