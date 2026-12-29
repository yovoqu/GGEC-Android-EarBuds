# YoAgent & YoBot 全量自底向上架构复审报告

> **复审范围**：`:lib_ai` → `:biz_agent`（Realtime Kernel / Dual-Brain / BackgroundLoop / Core Engines / Models）→ `:app`（Domain / Thin Provider / SessionOrchestrator / Call & Orb & Chat UI）→ `tmpdata/yoagent-architecture/` 蓝图文档  
> **对标参考**：LiveKit Agents、DeepMind Talker-Reasoner（System 1 / System 2 Shared Belief State）、Pipecat、AG-UI 协议事件分类、LangGraph Checkpoint & HITL Interrupt、OpenAI Agents SDK / Google ADK / OpenClaw Gateway

---

## 一、内核 God-Class 与补丁式状态字段清单（`:biz_agent`）

### 1.1 超大 God-Class 诊断

| 模块文件 | 代码行数 | 核心架构病灶 |
|---|---:|---|
| `biz_agent/.../realtime/RealtimeRunner.java` | 1,695 | 集会话生命周期、16 分支 `SessionSignal` 分发、重连/GoAway 换轨、Prompt 装配、环境语义仲裁、音频上行缓冲、媒体感知、工具异步/双脑桥接、250 行匿名 `Actions` 回调桥于一体，构造依赖高达 19 项。 |
| `biz_agent/.../realtime/RealtimeInboundRouter.java` | 992 | 直接读写 `RealtimeSessionState` 约 35 个包私有可变字段，同时经 22 个 `Actions` 回调反调 `RealtimeRunner`，形成强双向耦合；内嵌英文子串错误匹配 `isEmptyCommitBufferError`。 |
| `biz_agent/.../realtime/RealtimeSessionState.java` | 356 | 51 个裸可变字段充当全局黑板，无封装边界；与子状态机重复维护 `ambientBackgroundStream`、`autoCloseAfterSingleTurn`、`goAwayDrainPending`、`activeToolName` 等派生状态。 |
| `biz_agent/.../realtime/TurnEngine.java` | 398 | 外部压缩为 3 态后内部隐藏 5 个私有布尔值 + 3 个共享同一 `watchdogGen` 的看门狗，缺乏工具执行与人工审批挂起语义。 |

### 1.2 补丁型字段与状态泄漏清单

1. **`pendingOrphanedResponses`（启发式计数器补丁）**：看门狗超时后递增计数，但若 `cancelResponse()` 实际提前生效，计数残留 `> 0` 会误杀下一轮正常 Server-VAD 响应。**根治**：改为基于 `turnSeq` 与时间围栏的 `ActiveResponseLedger` 响应关联账本，新用户输入立即清除过期围栏。
2. **`turnSilenced`（四重过载布尔）**：混用暂停静音、孤儿丢弃、环境静默抑制、工具 `stay_silent` / 打断四种完全不同语义。**根治**：改为不可变 `ActiveResponse` 上的显式 `ResponseDisposition` 枚举。
3. **`activeResponseEpoch` / `activeResponseId` / `activeResponseItemId` / `activeResponseContentIndex`（散落 14 处手动重置）**：收拢为 `ActiveResponseLedger` 统一原子维护。
4. **`inFlightToolCallIds` + 单值 `activeToolName`（并发覆盖 + 25s Watchdog 误杀漏洞）**：
   - 多工具并行时后发覆盖先发 `activeToolName`；
   - `onToolCall` 与 `onResponseDone` 未挂起 `generationWatchdogTask`，超过 25 秒的长工具或 60 秒 HITL 人工审批会被看门狗误杀重置为 `IDLE`，留下悬空工具与审批票据。
   - **根治**：独立 `RealtimeToolBridge` 管理 `Map<String, ActiveToolExecution>`，在工具执行 / HITL 审批期间挂起 `generationWatchdog`，工具收敛后再恢复。
5. **`ambientTurnPromoted` / `proactiveUtteranceRecordedForTurn` / `pendingAmbientItemIds` / 无界 `suppressedAmbientItemIds`**：
   - `ambientTurnPromoted` 散落 5 处手动清零；`suppressedAmbientItemIds` 整会话只增不减造成内存泄漏。
   - **根治**：提取单职责 `AmbientObservationController`，封装有限 LRU 抑制表、按 `turnSeq` 绑定的仲裁生命周期与单点主动发言配额扣减。
6. **`goAwayDrainPending` 与 `TransportChannelFsm.drainClosePending` / `RealtimeDrainController.awaitingDrainClose` 双重标记**：收拢至 `TransportChannelFsm` 单一真源管理。
7. **`ambientBackgroundStream` & `autoCloseAfterSingleTurn` 冗余布尔**：与 `RealtimeSessionMode` 产生双写裂脑，全部删除改为从 `mode` 与回合上下文派生。
8. **`turnHadServerCommit` / `awaitingPairedResponseAfterCommit` / `turnHadResponse`**：收拢为 `TurnEngine` 显式上行提交子状态，消除散落标志。

---

## 二、快慢脑（System 1 ↔ System 2）断层与后台循环缺陷

1. **System 2 退化为无工具单次问答**：`DualBrainCoordinator.runIsolatedReasoner` 将 `tools` 写死为 `List.of()`、默认槽位错误指向 `DEFAULT_CHAT` 而非 `DEFAULT_REASONER`、忽略 `onReasoningDelta`、不支持取消任务、不支持多步推理与工具执行。
2. **Text `ReasoningLoop` 与 `DualBrainCoordinator` 语义错配**：`ReasoningLoop.executeReasonerEscalation` 期望异步返回真实推理结果，但 `AgentRuntimeCore` 将其接到 fire-and-forget 的 `escalateGoal` 并立刻返回占位字符串 `"Escalated asynchronously"`。
3. **System 2 回注 System 1 机制严重破坏对话完整性**：
   - `AgentRuntimeCore.onTaskCompleted` 用字符串拼接原始 JSON（存在 JSON 注入风险），通过 `SessionSignal.SendContent` 强行打断当前播报，并伪造一条 `AgentMessage.Role.USER` 原始 JSON 消息写进可见对话历史；
   - 当用户正忙或被冷却拦截时，System 2 结果直接丢进情景记忆且永不重试投递；
   - `DualBrainCoordinator.consumeInsight(taskId)` 全仓零调用，已完成洞见滞留信念板直至 FIFO 挤出；
   - 仅文本会话活跃时完全收不到 System 2 异步结果；
   - 异步后台工具绕过 `WorkingBeliefState`，UI 与 System 1 均不可见。
4. **`BackgroundLoopRunner` 关键治理钩子未接线**：`setSkipWhenBusyPredicate`、`isHeartbeatOk` 等在 `AgentRuntimeCore` 未接入生产链路。

---

## 三、中间状态模型坍塌与 `:app` 投影/UI 缺陷

### 3.1 内核中间态被全部压扁
- `AgentSessionSnapshot` 仅暴露 3 态 `AgentTurnState`（`IDLE / THINKING / SPEAKING`）与单一裸字符串 `activeToolName`；
- `AgentSessionSnapshot.pendingApproval` 在 Realtime 与 Text 三处构造点均写死 `null`；
- `RuntimeConversationService.onCoreRunEvent` 仅消费 `TextDelta` / `RunCompleted` / `ApprovalRequested`，彻底丢弃 `StateChanged`、`ReasoningDelta`、`ToolBatchStarted`、`ToolCallFinished`、`DelegationStarted`、`HandoffOccurred`，并把文本流输出误标为 `AgentTurnState.SPEAKING`；
- `WorkingBeliefSnapshot.ActiveTaskBrief.status` 为无类型字符串，且被 `AgentValueMapper` 整块丢弃，导致 Call / Orb / Chat 三端完全看不到慢脑任务与洞见；
- 缺少媒体压缩/上传（`UPLOADING_MEDIA`）、语音转写（`TRANSCRIBING`）、环境仲裁（`ARBITRATING`）、上下文装配（`PREPARING_CONTEXT`）、快脑思考（`THINKING_FAST`）、深脑推理（`REASONING_DEEP`）、结构化工具执行（`EXECUTING_TOOL` 含 `ToolCategory`/`ToolExecutionClass`/`ToolOrigin`/`ToolInvocationState`）、人工审批挂起（`AWAITING_APPROVAL`）、资源读取（`READING_RESOURCE`）、委派/交接（`DELEGATING`/`HANDING_OFF`）、文本流输出（`STREAMING_TEXT`）与播报排空（`DRAINING_PLAYBACK`）。

### 3.2 `:app` 领域、Provider 与 UI 缺陷清单
1. **`AiCallUiState.titleForTool` 字符串硬匹配补丁**：使用 `activeToolName.contains("_get_")` / `contains("_set_")` / `contains("photo")` 猜工具语义，彻底破坏 MCP、记忆、技能及非约定命名工具的展示。
2. **三套冲突的 UI 状态机 + `BotVisualState` 死代码**：
   - `BotPresentationMapper.projectBotVisualState` 生成的 `BotVisualState` 在 `ui/` 零读取；
   - `OrbUiMapper` 把 `muted`/`paused` 判断写在 `switch (rt.activity())` 之前，导致闭麦时悬浮球冻结在灰色 `MUTED` 而遮盖 `SPEAKING` / `THINKING`；
   - `OrbVisualState` 缺少独立 `PAUSED` 态，将暂停态与闭麦态混为一谈。
3. **悬浮球错误提示失效**：`AgentValueMapper` 正确隐藏英文 `errorDetail`（置 `null`），但 `OrbUiMapper` 仅读 `errorDetail` 未按 `errorKind` 映射本地化错误文案。
4. **HITL 审批契约断裂且 UI 零接线**：`PendingApproval` / `AgentPendingApproval` 缺少 `runId`，但 `AgentControlPort.resolveApproval` 要求传入 `runId`；`AiChatPage` 与通话/悬浮球均未渲染审批卡片。
5. **文本聊天 `AiRole.TOOL` 与图片附件丢失**：`AiChatUiMapper` 仅保留 `boolean fromUser`，把工具输出渲染为带原始 JSON 的普通助手气泡，图片字节被静默丢弃。
6. **`AppModelPoolAdapter` 与 `AgentMediaAdapter` 缺陷**：
   - `AppModelPoolAdapter` 的 `if/else` 分支无条件授予 `TOOL_CALLING`，且从未绑定 `ModelCapabilitySlot.DEFAULT_REASONER`，`DEFAULT_FAST_UTILITY` 被 `DEFAULT_CHAT` 提前占位覆盖；
   - `AgentMediaAdapter.mapCaptureErrorKind` 把麦克风 `PERMISSION` 错映射为 `AUTH_INVALID`（提示“API Key 无效”）。
7. **`AgentPlatformProviders` 60fps 文本全量重映射**：实时音频电平高频刷新无条件触发 `textChatAdapter.publish`，导致聊天记录被以音频帧率反复全量映射。
8. **`AgentSessionOrchestrator` 状态机与锁缺陷**：
   - `handleAmbientStream` 在检查 `gateway.isGlobalEnabled()` 前先污染 `ownership` 与 `activeAmbientEndpoint`；
   - `setAudioInputSource(BLUETOOTH_DEVICE)` 在无会话时错误将 `ownership` 设为 `HOST_CALL`；
   - `openOrAttachVoiceCall` 持有 `synchronized (stateLock)` 调用外部 `openSession` / `startMediaStream`；
   - `onPhysicalActivityStart` 在 `usePrivate == true` 时漏调 `endpoint.startMediaStream()`。
9. **`AiCallScreen` / `AiCallViewModel` 细节缺陷**：短按打断通过 `onBeginInstantMessage` + `onCancelInstantMessage` 副作用绕路而非调用已接线的 `Listener.onInterrupt()`；通话计时器采用易漂移的 `postDelayed(1000L)` 而非单调墙钟差值。

---

## 四、根治改造原则

1. **强类型中间态契约**：在 `:biz_agent/model/session/` 与 `:biz_agent/model/cognition/` 建立结构化 `TurnActivityStage`、`ActiveToolExecution`、`MediaTransferState`、`SessionActivitySnapshot` 与 `SlowBrainTaskStatus`，全链路单源透传至 `:app` 三端 UI，彻底删除字符串猜测逻辑。
2. **Realtime 内核高内聚拆分**：将 `RealtimeRunner`、`RealtimeInboundRouter`、`RealtimeSessionState` 解耦为 `ActiveResponseLedger`、`AmbientObservationController`、`RealtimeToolBridge`、`TransportChannelFsm`（含 GoAway 换轨）与工具感知 `TurnEngine`。
3. **双脑闭环打通**：赋予 `DualBrainCoordinator` 真实 `DEFAULT_REASONER` 路由、多步只读/安全工具执行、进度流式上报、任务取消与无伪造气泡的 `System2DeliveryQueue` 回注闭环。
4. **宿体三端统一投影**：建立单一规范视觉优先级，补齐 `OrbVisualState.PAUSED`、全链路错误本地化、HITL 审批交互、工具卡片与图片渲染、以及快慢脑并行状态指示。

---

## 五、18 个业界标杆仓库横向架构对标研究（18-Repo Benchmark Research）

在自底向上重构前，围绕 **9 引擎统一 Harness** 与 **5 大核心架构原则**（模型无关底座、Memory vs Context 分离、Tool vs MCP 分离、Workflow vs Skill 分离、统一 12 态生命周期控制），对 18 个代表性开源 Agent / Realtime / Memory / Workflow / Protocol 标杆进行了横向对标分析：

| 对标维度 | 标杆项目（共 18 项） | 提炼的关键架构模式 | YoAgent Harness 端侧落地设计 |
|---|---|---|---|
| **Agent Harness 与多代理编排** | 1. **OpenAI Agents SDK**<br>2. **Anthropic Claude Agent SDK**<br>3. **Google ADK**<br>4. **Microsoft AutoGen / Agent Framework**<br>5. **CrewAI**<br>6. **PydanticAI**<br>7. **Strands Agents** | 单会话串行控制、显式 Handoff vs 上下文隔离 SubAgent、结构化并发取消、类型化工具校验、Prompt Cache 前缀稳定、跨厂商协议一致性 | `RunCoordinator` + `ReasoningLoop`（12 态 `AgentRunState`）、`PauseGate` + `RunCheckpointStore`、`ActiveRunContextRegistry` 跨线程显式子代理深度与预算传播、`ModelRoutingPort` 五大厂商保真 |
| **持久化工作流与中断恢复** | 8. **LangGraph**<br>9. **Temporal / Restate**<br>10. **LlamaIndex Workflows** | Superstep 确定性状态图、强类型检查点、多中断 HITL `interrupt()` / `resume()`、指数退避重试与 Saga 逆向补偿 | `SuperstepWorkflowEngine` + `DurableWorkflowCheckpointStore` + `TypedJsonCheckpointCodec` + `WorkflowInterruptBridge` + `RetryAndSagaController` + `WorkflowRuntimeBridge` |
| **长程认知记忆与上下文工程** | 11. **Letta (MemGPT)**<br>12. **Mem0**<br>13. **Zep / Graphiti** | 工作上下文与持久化记忆物理分离、双时态事实冲突消解（`validFrom/validTo`）、离线 Sleep-Time 记忆巩固、混合向量+图谱+BM25 检索 | 三区隔离 `ContextAssembler` / `ConversationCompactor`（含 `CONTEXT_LENGTH` 紧急压缩自愈）+ 双存储 SPI（`DocumentVaultMemoryEngine` / `SqliteHybridMemoryEngine`）+ `BiTemporalConflictResolver` + `SleepTimeConsolidator` |
| **技能、工具治理与策略网关** | 14. **OpenClaw Gateway**<br>15. **MCP Official SDK (2025-11-25)**<br>16. **AG-UI / ACP Protocol** | `agentskills.io` `SKILL.md` 三阶渐进披露、本地 Tool 与远端 MCP 严格解耦、Streamable HTTP + 独立 SSE 池、确定性外置安全策略引擎与标准前端/客户端协议事件 | `SkillEngineImpl` + 唯一 `ToolPort` + 一等 `PolicyPort` / `DefaultPolicyEngine`（7 `PolicyPhase` + `PolicyAuditStore`）+ `StreamableHttpMcpTransport` 五原语桥接 + ACP 控制面缝 |
| **实时语音与双脑认知** | 17. **LiveKit Agents / Pipecat**<br>18. **DeepMind Talker-Reasoner** | 快媒体面与慢认知面物理隔离、`turnEpoch` 原子打断、`TURN_BASED_REALTIME` vs `FULL_DUPLEX_LIVE` 双协议栈区分、System 1/2 共享信念板 | 3 层正交实时 FSM + `ActiveResponseLedger` + `RealtimeToolBridge` + `AmbientObservationController` + `YoModelCategory.LIVE` vs `REALTIME` + `DualBrainCoordinator` (`WorkingBeliefState`) |

---

## 六、Wave 0–5 自底向上全栈重构闭环与 P0/P1 验证矩阵

按 **L0 `:lib_ai` → L1 核心引擎（Execution / Policy / Context / Memory / Skill / Tool / MCP / Workflow / Realtime & DualBrain）→ L3 `:app` 领域/适配/UI → 纯蓝图与审计文档** 顺序完成 6 个波次（Wave 0–5）的端到端重构闭环：

| 波次 | 覆盖引擎 / 层级 | 关键 P0/P1 缺陷闭环项 | 核心落地组件与验证测试 | 状态 |
|---|---|---|---|---|
| **Wave 0** | **L0 `:lib_ai` & Model Gateway**（Engine 9 模型与协议底座） | • **P0**：区分 `YoModelCategory.LIVE` vs `REALTIME`（`canServe()` 互不替代，`streamingVoice()` 统一识别）与 `YoRealtimeSessionKind`（`FULL_DUPLEX_LIVE` vs `TURN_BASED_REALTIME`）<br>• **P0**：按官方 `/v1/live/sessions` 规范重构 `OpenAiLiveProtocol` & `YoLiveSessionOptions`（`speech_eagerness`、`delegation`、`instructions/commentary/thinking.append`、`mute/unmute`）<br>• **P1**：跨厂商一致性修复——Anthropic `thinking.signature` / `redacted_thinking` 与并行 `tool_result` + 图片顺序归并、Gemini `thoughtSignature` 持久化与 `thinkingLevel/thinkingBudget` 互斥、DeepSeek/Qwen `thinking` & `reasoning_content` 回传、`LibAiErrorMapper` 精准识别 `CONTEXT_LENGTH` / 429 `Retry-After` | `YoModelCategory`、`YoLiveSessionOptions`、`OpenAiLiveProtocol`、`LibAiModelGateway`、`ModelRoutingPort`、`ModelRoutingApi`<br>单测：`OpenAiLiveAndRealtimeIsolationTest`、`ProtocolParityAndErrorHardeningTest`、`LibAiModelGatewayBridgeTest`、`ModelRouterAndCircuitBreakerTest` | **已闭环** |
| **Wave 1** | **Engine 1 Execution Core & Engine 9 First-Class Policy Engine** | • **P0**：`AgentRunState` 升级至完整 12 态 FSM（补齐 `RETRY_BACKOFF`、`PAUSED`），落地 `PauseGate` + `RunCheckpointStore`（`FileRunCheckpointStore`）、步超时 `stepTimeoutMs` + 抖动指数退避、首字前 Failover 与 `CONTEXT_LENGTH` 单次紧急压缩自愈<br>• **P0**：`BudgetGovernor` 增加可重入 `pauseWallClock()` / `resumeWallClock()`，在 `AWAITING_APPROVAL` 与 `PAUSED` 态冻结墙钟计时<br>• **P0**：引入 `ActiveRunContextRegistry` 与 `SubAgentPort.delegate(..., int depth)` 实现跨线程池显式子代理深度与剩余预算传播（经 `RunBudget.clampTo` 防膨胀）<br>• **P0**：提炼一等 `PolicyPort` / `DefaultPolicyEngine`（7 `PolicyPhase`、单一实时 `RuntimeFlags`、扩展 `SecretRedactor` 覆盖 PEM/AWS/GitHub/JWT/OpenAI/Anthropic/Google/Bearer/JSON、`PolicyAuditStore` + `GovernanceApi.recentPolicyAudits()`） | `AgentRunState`、`RunBudget`、`RunCheckpoint`、`RunCheckpointStore`、`PauseGate`、`ReasoningLoop`、`RunCoordinator`、`SubAgentRunner`、`ActiveRunContextRegistry`、`PolicyPort`、`DefaultPolicyEngine`、`PolicyAuditStore`、`SecretRedactor`、`GovernanceApi`<br>单测：`AgentHarnessLifecycleTest`、`PolicyEngineAndAuditTest` | **已闭环** |
| **Wave 2** | **Engine 2 Context / Engine 3 Memory / Engine 4 Skill** | • **P1**：`ContextAssembler` / `PromptComposer` / `ToolResultCleaner` / `ConversationCompactor` 强化前缀缓存锚点稳定性、校准 Token 计量与紧急压缩回退路径<br>• **P1**：`DocumentVaultMemoryEngine`、`SqliteHybridMemoryEngine`、`BiTemporalConflictResolver`、`HybridMemoryRetriever`、`SleepTimeConsolidator` 与 `MemoryTools` 统一契约与冲突消解边界强化<br>• **P1**：`SkillEngineImpl` / `SkillActivationTools` 巩固三阶渐进披露、路径沙箱与工具目录变更联动重评 | `ContextAssembler`、`ConversationCompactor`、`DocumentVaultMemoryEngine`、`SqliteHybridMemoryEngine`、`MemoryTools`、`SkillEngineImpl`<br>单测：`ContextAssemblerTest`、`ConversationCompactorTest`、`PromptComposerTest`、`ToolResultCleanerTest`、`MemoryToolsTest`、`SqliteHybridMemoryEngineContractTest`、`SleepTimeConsolidatorTest`、`SkillEngineImplTest` | **已闭环** |
| **Wave 3** | **Engine 5 Tool / Engine 6 MCP / Engine 7 Workflow** | • **P0**：`ToolEngineImpl` 与 `HitlPolicyEngine` 全面接入 `PolicyPort`（含修订参数二次 `evaluateToolArguments` 校验、超时与取消双向唤醒、读写屏障挂起续跑 `remainingCalls`）<br>• **P0**：`StreamableHttpMcpTransport` 与 `McpServerSessionFsm` / 5 大 MCP Bridge（Tool / Resource / Prompt / Sampling / Elicitation）强化会话代际安全、独立 SSE 池与反向请求策略审计<br>• **P1**：`SuperstepWorkflowEngine`、`WorkflowRuntimeBridge`、`WorkflowInterruptBridge` 与 `RetryAndSagaController` 补齐强类型恢复与运行时桥接闭环 | `ToolEngineImpl`、`HitlPolicyEngine`、`StreamableHttpMcpTransport`、`McpServerSessionFsm`、`SuperstepWorkflowEngine`、`WorkflowRuntimeBridge`<br>单测：`ToolEngineHardeningTest`、`McpProtocolAndSessionFsmTest`、`McpBridgesAndTemplateTest`、`StreamableHttpMcpTransportTest`、`McpStreamableHttpIntegrationTest`、`WorkflowRuntimeBridgeAndRecoveryTest` | **已闭环** |
| **Wave 4** | **Engine 8 Realtime & DualBrain + L3 `:app` 宿体与三端 UI** | • **P0**：拆解 `RealtimeRunner` / `RealtimeInboundRouter` / `RealtimeSessionState`，落地 `ActiveResponseLedger`、`AmbientObservationController`、`RealtimeToolBridge` 与工具感知 `TurnEngine`（挂起 25s Watchdog）<br>• **P0**：打通 `DualBrainCoordinator` 真实 `DEFAULT_REASONER` 路由、只读/安全工具执行、进度回传、取消与无伪造气泡 `System2DeliveryQueue` + `consumeInsight(taskId)` 闭环<br>• **P0/P1**：建立强类型 `TurnActivityStage` / `ActiveToolExecution` / `SessionActivitySnapshot` / `SlowBrainTaskStatus` 贯穿 `:app` 三端 UI，消除工具名字符串硬匹配、补齐 `OrbVisualState.PAUSED` / 本地化错误 / HITL 审批卡片 / 工具与图片聊天渲染 / `AgentSessionOrchestrator` 锁与所有权缺陷 | `ActiveResponseLedger`、`AmbientObservationController`、`RealtimeToolBridge`、`TurnEngine`、`DualBrainCoordinator`、`SessionActivitySnapshot`、`AgentSessionOrchestrator`、`OrbUiMapper`、`AiCallUiState`、`AiChatUiMapper`<br>单测：`TypedActivityAndDualBrainTest`、`DualBrainAndToolGovernanceTest`、`AiCallUiStateTest`、`OrbUiMapperTest`、`BotPresentationMapperTest` | **已闭环** |
| **Wave 5** | **架构门禁与文档对齐** | • **P1**：保持 `tmpdata/yoagent-architecture/` 纯目标架构蓝图纪律（升级 9 引擎全景、五大核心架构原则、12 态执行核、一等 Policy Engine、LIVE vs REALTIME 与跨厂商协议规范）<br>• **P1**：于 `docs/yoagent-deep-architecture-audit.md` 收口 18 仓库对标研究与 Wave 0–5 全量 P0/P1 闭环矩阵 | `tmpdata/yoagent-architecture/{README,01,05,08,09}.md`、`docs/yoagent-deep-architecture-audit.md` | **已闭环** |
| **Wave 6** | **GPT-Live × Agent Harness 全双工委派闭环** | • **P0**：`OpenAiLiveProtocol` 强制显式序列化 `"delegation_id": null`（或具体 ID）+ 480-token 安全裁剪守卫（官方 500-token 硬上限）+ `AssistantTranscriptDone` / `UsageUpdated` 独立事件防打断尾音<br>• **P0**：扩展 `ModelCapability`（`NATIVE_FULL_DUPLEX` / `CLIENT_DELEGATION` / `LIVE_CONTEXT_INJECTION`）与 `RealtimeChannel` 三大 Live 原语（`appendThinking` / `appendCommentary` / `appendInstructions`），新增协议无关 `RealtimeDelegationPort` + `HarnessDelegationBridge` 将 `session.delegation.created` 接通完整 `RunCoordinator / ReasoningLoop`（全量启用写工具、Policy、HITL、Memory、Skill、MCP 及多模态慢脑视觉理解）并自动回收临时委派会话<br>• **P1**：建连指令自动注入可委派能力摘要、`speech_eagerness` 按模式映射、重连历史走 `thinking` 静默回注、System 2 洞见走 `commentary`、模式切换走 `instructions.append`、非视觉通道跳过静音 primer、手动打断建立有界尾音丢弃围栏 | `OpenAiLiveProtocol`、`YoRealtimeOutput`、`ModelCapability`、`RealtimeModelProfile`、`ModelGatewayPort`、`RealtimeDelegationPort`、`HarnessDelegationBridge`、`LibAiModelGateway`、`ActiveResponseLedger`、`RealtimeInboundRouter`、`RealtimeRunner`<br>单测：`OpenAiLiveAndRealtimeIsolationTest`、`ProtocolParityAndErrorHardeningTest`、`LiveFullDuplexDelegationTest`、`HarnessDelegationBridgeTest`、`LibAiModelGatewayBridgeTest` | **已闭环** |
