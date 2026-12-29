# 01 执行与编排核心（Execution & Orchestration Core）

> **所属层**：L1 YoAgent Harness（`com.yovo.biz_agent.internal.kernel.core`）  
> **设计原则**：全通道统一执行核 · 12 态完整生命周期原语 · 单会话串行泳道 · 物理隔离线程池 · 结构化并发取消树 · 双脑异步协同

---

## 一、模块定位与职责边界

执行与编排核心是整个 YoAgent Harness 的中枢调度器，**统一承接文本回合、实时语音委派、子智能体任务、后台定时任务与主动关怀脉冲的推理执行**：

- **唯一执行路径与统一生命周期控制**：所有非实时媒体帧的推理回合全部经由 `RunCoordinator` → `SessionLaneQueue` → `ReasoningLoop` 执行，在全通道提供 100% 一致的 **Timeout**（单步超时 + 墙钟上限）、**Retry**（首字前抖动指数退避与健康端点 Failover + `CONTEXT_LENGTH` 紧急压缩自愈）、**Cancel**（父子级联取消与防悬空 `tool_call_id` 清理）、**Pause / Resume**（`PauseGate` + `RunCheckpointStore` 持久化检查点）、**HITL**（挂起冻结墙钟 + 超时安全拒签唤醒）与 **Steer**（在途动态纠偏注入）控制原语。
- **双原语协同**：同时提供转移主控权的 **`HandoffRouter`**（共享会话历史）与上下文隔离的 **`SubAgentRunner`**（通过 `ActiveRunContextRegistry` 跨线程显式传播嵌套深度与剩余预算，派生独立 `childRunId` 并回传压缩结论）。
- **大小脑解耦**：通过 **`DualBrainCoordinator`** 连接低延迟 System 1（快响应）与深度推理 System 2（慢思考），以持久化 `WorkingBeliefState` 为共享信念板。
- **跨引擎解耦**：仅依赖 `internal/port/*`（`ContextPort`、`ToolPort`、`MemoryPort`、`SkillPort`、`PolicyPort`、`ModelGatewayPort`、`ModelRoutingPort`、`SubAgentPort`、`SessionStore`）。

---

## 二、总体分层架构与隔离线程池拓扑

### 2.1 核心模块架构图

```mermaid
flowchart TB
    subgraph L4_API["对外门面 (Public API)"]
        RunApi["RunApi (submitRun / pauseRun / resumeRun / steerRun / cancelRun / resolveApproval)"]
        ConvApi["ConversationApi (统一映射为 Session 级 Run 提交)"]
    end

    subgraph L3_COORD["协调、泳道与检查点层 (Coordination, Lane & Checkpoint)"]
        Coord["RunCoordinator\n(Run 注册表 / 有界 Recent LRU / 审批路由表 / PauseGate 调度)"]
        Lane["SessionLaneQueue\n(单会话串行写者 / INTERRUPT | STEER | FOLLOWUP)"]
        Ckpt["RunCheckpointStore (FileRunCheckpointStore / InMemory)\nPauseGate (协作暂停恢复 + CancellationScope 级联解阻)"]
        Handoff["HandoffRouter\n(原子主控切换 / 深度上限 / 摘要与状态增量移交)"]
        SubMgr["SubAgentRunner + ActiveRunContextRegistry\n(跨线程显式深度与剩余预算传播 / 审批上浮注册)"]
        Dual["DualBrainCoordinator\n(System 1 <-> WorkingBeliefState <-> System 2 唯一写者)"]
    end

    subgraph L2_LOOP["推理循环与治理层 (Reasoning & Resilience)"]
        Loop["ReasoningLoop (12 态 FSM)\nAssemble -> Infer(步超时/退避/Failover/CONTEXT_LENGTH 紧急压缩) -> ToolBatch -> Observe -> Synthesize"]
        Budget["BudgetGovernor\n(步数/工具数/Token/墙钟/步超时上限 + HITL/PAUSED 墙钟冻结 + deriveChildBudget)"]
        LoopDet["LoopDetector\n(重复参数哈希 + 连续校验失败熔断)"]
        Cancel["CancellationScope\n(父子级联取消树 + 200ms 优雅收敛)"]
    end

    subgraph L1_PORTS["依赖端口 (Internal Ports — 零跨引擎实现耦合)"]
        MRouter["ModelRoutingPort (5 角色槽选型 / 429 冷却 / 5xx 熔断 / 健康排序)"]
        Policy["PolicyPort (一等策略引擎: INPUT / TOOL / MODEL_OUTPUT + 单一 RuntimeFlags + Audit)"]
        Ports["ContextPort | ToolPort | MemoryPort | SkillPort | ModelGatewayPort | SessionStore"]
        Tracer["AgentTracer + AgentEventBus (TraceId / SpanId 树)"]
    end

    RunApi --> Coord
    ConvApi --> Coord
    Coord --> Lane --> Loop
    Coord --> Ckpt
    Loop --> Ckpt
    Loop --> Budget
    Loop --> LoopDet
    Loop --> Cancel
    Loop --> Policy
    Loop --> Handoff
    Loop --> SubMgr
    SubMgr --> Coord
    Loop --> Dual
    Loop --> MRouter
    Coord --> Tracer
    Loop --> Ports
    MRouter --> Ports
```

### 2.2 物理隔离线程池拓扑（零嵌套阻塞饥饿）

每一类具有不同阻塞特征与延迟 SLA 的工作必须运行在**物理隔离的专用执行池**中，严禁跨级共享阻塞线程：

| 执行池名称 | 线程模型 | 专属职责 | 严禁运行的工作 |
|---|---|---|---|
| **`ActorLane`** | 1 线程 (`yo-agent-actor`) | 实时状态机迁移、轻量内存状态更新、快照序号发布 | 磁盘 `fsync()`、数据库 I/O、HTTP/WS 阻塞等待、ML 推理 |
| **`NetIoPool`** | 弹性池 4–16 线程 (`yo-agent-net`) | HTTP/SSE 模型流回调、Token 计数、Embedding 请求 | 任何 `future.get()` / `latch.await()` 阻塞等待其他回调 |
| **`McpSsePool`** | 独立守护池 2–16 线程 (`yo-agent-mcp-sse`) | MCP Server 长连接 GET SSE 读取循环（`readTimeout=0`） | 通用 RPC、模型调用、定时任务 |
| **`ToolExecPool`** | 4–8 线程 (`yo-agent-tool`) | `ToolBatchScheduler` 并发只读批次与串行写屏障工具执行 | 模型流回调 |
| **`OrchestrationPool`** | 4–8 线程 (`yo-agent-orch`) | `RunCoordinator`、`SubAgentRunner`、`SuperstepWorkflowEngine` 推进 | `NetIoPool` 的底层回调派发 |
| **`BackgroundPool`** | 2 线程低优先级 (`yo-agent-bg`) | `DualBrainCoordinator` System 2、Sleep-Time 巩固、`CronScheduler` 隔离任务、`WorkingBeliefState` 异步落盘 | 实时语音热路径 |
| **`TimerWheel`** | 1–2 线程 (`yo-agent-timer`) | Watchdog、重连退避、90s 热保温、HITL 超时倒计时、Routine 触发投递（仅投递到 `BackgroundPool`） | 任何业务执行、存储写入、锁等待 |
| **`CallbackExecutor`** | 宿主主线程 | `RuntimeObserver` / `WakeupListener` UI 快照推送 | 任何计算或 I/O |

---

## 三、核心状态机设计

### 3.1 统一任务生命周期状态机（`AgentRunState` — 12 态）

```mermaid
stateDiagram-v2
    [*] --> QUEUED : submitRun() 入 SessionLaneQueue

    QUEUED --> PREPARING : 获得会话泳道执行权 + 创建 CancellationScope + 注册 ActiveRunContextRegistry
    QUEUED --> CANCELLED : 排队期收到取消或被 INTERRUPT 抢占
    QUEUED --> FAILED : 启动前硬失败

    PREPARING --> REASONING : PolicyPort(INPUT) 通过(含 sanitizedPayload 回流) + ContextPort 装配完成
    PREPARING --> PAUSED : 准备边界命中 PauseGate.requestPause() -> 持久化 RunCheckpoint + 冻结墙钟
    PREPARING --> FAILED : PolicyPort 阻断 / 全局关闭 / 离线 / 装配失败
    PREPARING --> CANCELLED : CancellationScope 取消

    REASONING --> RETRY_BACKOFF : 首字前命中 429/5xx/步超时(stepTimeoutMs) 且未超 maxModelRetries -> 抖动指数退避 / 切换端点
    REASONING --> REASONING : 首字前命中 CONTEXT_LENGTH -> 执行单次紧急压缩自愈并重建 Prompt 后重推
    REASONING --> EXECUTING_TOOLS : 模型发出 ToolCalls 且未超步数/工具预算
    REASONING --> AWAITING_APPROVAL : 直接命中需人工确认的动作
    REASONING --> DELEGATING : 触发 Handoff / SubAgent / System 2 升级
    REASONING --> PAUSED : 安全边界命中 PauseGate -> 落盘 RunCheckpoint + 冻结墙钟
    REASONING --> FINALIZING : finish=STOP 或触发软预算收尾总结
    REASONING --> FAILED : 硬预算耗尽 / LoopDetector 熔断 / 全候选端点不可用或重试耗尽
    REASONING --> CANCELLED : CancellationScope.cancel()

    RETRY_BACKOFF --> REASONING : 抖动退避到期 (25ms 取消轮询切片) -> 重试或 Failover 至下一健康端点
    RETRY_BACKOFF --> PAUSED : 退避期间收到 PauseGate 请求 -> 持久化检查点并暂停
    RETRY_BACKOFF --> FAILED : 重试预算耗尽或不可恢复故障
    RETRY_BACKOFF --> CANCELLED : 退避期间收到取消信号立即中止

    EXECUTING_TOOLS --> AWAITING_APPROVAL : 任一工具命中 PolicyPort/HITL 挂起 (冻结墙钟)
    EXECUTING_TOOLS --> DELEGATING : 批次结果触发 Handoff / Reasoner 升级
    EXECUTING_TOOLS --> REASONING : 全部批次完成且结果原子配对落盘 (合并 steeringInbox 指令)
    EXECUTING_TOOLS --> PAUSED : 批次完成后安全边界命中 PauseGate
    EXECUTING_TOOLS --> FINALIZING : 工具直出终态
    EXECUTING_TOOLS --> FAILED : 不可恢复错误或预算耗尽
    EXECUTING_TOOLS --> CANCELLED : 取消信号 + 原子清理悬空 tool_call_id

    AWAITING_APPROVAL --> EXECUTING_TOOLS : 批准(ALLOW_ONCE/ALLOW_SESSION) -> 恢复墙钟并续跑当前与 remainingCalls
    AWAITING_APPROVAL --> DELEGATING : 批准后进入委派
    AWAITING_APPROVAL --> REASONING : 拒绝/DENY_ALWAYS/超时(安全拒签) -> 恢复墙钟并注入拒绝原因重规划
    AWAITING_APPROVAL --> PAUSED : 审批挂起期外部请求暂停
    AWAITING_APPROVAL --> FINALIZING : 策略要求直接收敛回复
    AWAITING_APPROVAL --> FAILED : 审批链路不可恢复异常
    AWAITING_APPROVAL --> CANCELLED : 取消信号 -> 注销票据 + 恢复墙钟 + 原子清理悬空 tool_call_id

    DELEGATING --> REASONING : Handoff 切换完成 / SubAgent 或 System 2 返回结构化摘要
    DELEGATING --> PAUSED : 委派收敛后命中 PauseGate
    DELEGATING --> FINALIZING : 委派产出终态结果
    DELEGATING --> FAILED : 委托失败且不可降级
    DELEGATING --> CANCELLED : 父取消树级联终止子任务

    PAUSED --> PREPARING : resume(resumeNote?) 从准备阶段恢复 + 恢复墙钟 + 注入恢复备注
    PAUSED --> REASONING : resume(resumeNote?) 从推理边界恢复 + 恢复墙钟 + 删除临时检查点
    PAUSED --> EXECUTING_TOOLS : resume(resumeNote?) 恢复待续工具批次 + 恢复墙钟
    PAUSED --> FAILED : 检查点损坏或恢复失败
    PAUSED --> CANCELLED : 暂停期收到 cancel() -> PauseGate 级联解阻并清理检查点

    FINALIZING --> COMPLETED : PolicyPort(MODEL_OUTPUT) 通过 + SessionStore 乐观锁提交 + 清理检查点 + Usage 结算
    FINALIZING --> FAILED : PolicyPort(MODEL_OUTPUT) 阻断或落盘失败
    FINALIZING --> CANCELLED : 收尾期取消

    COMPLETED --> [*]
    FAILED --> [*]
    CANCELLED --> [*]
```

### 3.2 核心韧性与生命周期控制原语

| 原语 | 核心组件 | 确定性语义保证 |
|---|---|---|
| **步超时与抖动退避重试** | `RunBudget` + `ReasoningLoop` | 单次模型推理受 `stepTimeoutMs`（默认 35s）约束；首字前命中 `429` / `5xx` / 网络抖动 / 步超时时迁入 `RETRY_BACKOFF`，按 `[retryInitialBackoffMs, retryMaxBackoffMs]` 施加随机抖动指数退避（尊重服务端 `Retry-After` 并通过 25ms 轮询切片保证随时响应取消或暂停），同批次健康端点自动 Failover。 |
| **`CONTEXT_LENGTH` 紧急压缩自愈** | `ReasoningLoop` + `ContextPort` | 首字前若模型返回 `AgentError.Kind.CONTEXT_LENGTH`，循环不直接失败，而是自动触发**单次紧急增量压缩**（`ConversationCompactor`）并重新装配 `PromptBlock` 后原地重推；仅当压缩后仍超限时才终止为 `FAILED`。 |
| **协作式暂停与持久化检查点** | `PauseGate` + `RunCheckpointStore` (`FileRunCheckpointStore`) | 外部调用 `RunApi.pauseRun` / `RunHandle.pause` 后，在下一个安全边界落盘不可变 `RunCheckpoint`（含 `runId/sessionId/activeAgentId/state/stepCount/toolCallsUsed/handoffCount/pausedReason/dynamicContextNote`）并迁入 `PAUSED`；`PauseGate.awaitResume(scope)` 绑定 `CancellationScope` 级联解阻；调用 `resume(resumeNote)` 时恢复执行并将 `resumeNote` 注入动态上下文。 |
| **HITL / PAUSED 墙钟冻结** | `BudgetGovernor.pauseWallClock()` / `resumeWallClock()` | 进入 `AWAITING_APPROVAL` 或 `PAUSED` 期间，通过可重入计数器 `wallClockPauseDepth` 精确冻结墙钟计时，等待人类审批或外部恢复的时长绝不消耗 `maxWallTimeMs` 预算。 |
| **运行中纠偏 (`STEER`)** | `RunApi.steerRun` / `RunHandle.steer` / `SessionLaneQueue` | 新纠偏指令投递至在途 Run 的 `steeringInbox`，在下一推理步前自动合并入动态上下文，无需打断重跑整轮会话。 |
| **跨线程显式子代理深度与预算传播** | `ActiveRunContextRegistry` + `SubAgentRunner` + `SubAgentPort` | 活跃 Run 按 `runId` 注册于 `ActiveRunContextRegistry`（终态必注销）；当工具在独立 `ToolExecPool` 触发子代理委派时，通过 `SubAgentPort.delegate(..., int depth)` 显式传递嵌套深度（默认上限 `maxSubAgentDepth = 3`，彻底消除 `ThreadLocal` 跨线程丢失风险），并经 `BudgetGovernor.deriveChildBudget` 与 `RunBudget.clampTo` 严格收紧子预算。 |

### 3.3 会话泳道并发裁决状态机（`SessionLaneQueue`）

```mermaid
stateDiagram-v2
    [*] --> IDLE : 无活跃写者

    IDLE --> ACTIVE : 队头 Run 出队获得写锁
    ACTIVE --> IDLE : Run 到达终态并释放写锁 (队列空)
    ACTIVE --> ACTIVE : Run 到达终态 -> 立即弹出下一 FOLLOWUP Run

    ACTIVE --> ACTIVE : 新输入到达策略=STEER -> 注入当前 Run 的 steeringInbox (下一推理步合并)
    ACTIVE --> ACTIVE : 新输入到达策略=FOLLOWUP -> 压入 FIFO 队列等待当前 Run 完成
    ACTIVE --> PREEMPTING : 新输入到达策略=INTERRUPT (如语音 Barge-In / 用户终止)

    PREEMPTING --> ACTIVE : 当前 Run CancellationScope 触发并收敛 -> 立即启动抢占 Run
```

### 3.4 双脑异步协同状态机（`SlowBrainTaskStatus` & `System2DeliveryQueue`）

System 1（实时快脑 Talker）与 System 2（深思慢脑 Reasoner）通过强类型共享信念板 `WorkingBeliefState`（内含 `SlowBrainTaskStatus`）与专用投递队列 `System2DeliveryQueue` 解耦协同：

```mermaid
stateDiagram-v2
    [*] --> QUEUED : System 1 升级任务 (escalate_to_reasoner / 复杂异步工具)
    QUEUED --> RETRIEVING_MEMORY : BackgroundPool 领取任务 (绑定 DEFAULT_REASONER)
    RETRIEVING_MEMORY --> REASONING : 记忆检索完成 -> 进入多步深推理循环
    REASONING --> EXECUTING_TOOL : 触发只读/安全检索或分析工具 (实时更新 activeToolName / stepCount)
    EXECUTING_TOOL --> AWAITING_APPROVAL : 命中 Sentinel HITL 审批门禁
    AWAITING_APPROVAL --> EXECUTING_TOOL : 人类批准继续
    AWAITING_APPROVAL --> REASONING : 人类拒绝/超时 -> 重规划
    EXECUTING_TOOL --> REASONING : 工具返回结果继续推演
    REASONING --> SYNTHESIZING : 收敛结论与结构化摘要
    SYNTHESIZING --> AWAITING_DELIVERY : 写入 WorkingBeliefState (insightId=taskId) 并入 System2DeliveryQueue
    AWAITING_DELIVERY --> DELIVERED : 通道空闲且主动性门禁放行 -> 系统级指令注入 (绝不伪造 Role.USER 气泡)
    DELIVERED --> COMPLETED : 调用 consumeInsight(taskId) 清理信念板并沉淀 Episodic Memory
    QUEUED --> CANCELLED : 用户取消 / Barge-In 级联中止
    REASONING --> CANCELLED : 用户取消 / 超时中止
    REASONING --> FAILED : 端点不可用 / 预算耗尽
    COMPLETED --> [*]
    CANCELLED --> [*]
    FAILED --> [*]
```

**双脑协同硬约束**：
- **同步与异步双模式**：实时语音通道调用 `escalateGoal(...)` 异步非阻塞返回（System 1 先简短口头确认）；文本 `ReasoningLoop` 通过 `escalateGoalAsync(...)` 持有 `CompletableFuture` 等待真实 System 2 结论回流当前回合。
- **绝不伪造用户发言**：System 2 成果到达实时会话时走专用 `SessionSignal.DeliverSystem2Insight`，在 System 1 回到 `IDLE` 且主动性门禁放行时以系统上下文/回复指令平滑口播，绝不向 `sessionMessages` 伪造 `Role.USER` 原始 JSON；若当前正忙或静音/暂停，保留于 `System2DeliveryQueue` 等待下次 `IDLE` 自动排空。
- **单点消费闭环**：成果送达语音或文本通道后必须立即调用 `consumeInsight(taskId)`，避免过期洞见反复占用 Prompt 槽位。

---

## 四、关键不变量与 Java 21 接口契约

### 4.1 核心运行不变量
1. **历史原子配对**：在 `EXECUTING_TOOLS` 或 `AWAITING_APPROVAL` 期间发生取消时，已提交的 `assistant(tool_calls)` 必须在同一事务中补齐 `tool_result(cancelled)` 或整组回滚；删除单条 `TOOL` 消息时联动清理对应 `ToolInvocation`。
2. **完整剩余批次续跑**：单轮工具批次在某写屏障工具处挂起审批后，`SuspendedRunState` 必须持久化保存 `collectedOutputs`、`pendingTickets` 与 `remainingCalls`；审批完成后循环续派全部 `remainingCalls`。
3. **跨线程显式子代理深度与预算硬界**：`SubAgentRunner` 通过 `ActiveRunContextRegistry` 与 `SubAgentPort.delegate(..., int depth)` 跨线程显式传播父 Run 深度、取消树与剩余预算，经 `BudgetGovernor.deriveChildBudget` 与 `RunBudget.clampTo` 严格收紧子预算，强制限制最大嵌套深度（默认 `DEFAULT_MAX_SUB_AGENT_DEPTH = 3`），并将子代理的 `ApprovalBridge` 注册到 `RunCoordinator` 全局路由表。
4. **暂停检查点与墙钟冻结一致性**：进入 `PAUSED` 或 `AWAITING_APPROVAL` 必须成对调用 `BudgetGovernor.pauseWallClock()` / `resumeWallClock()`；进入终态时必须删除对应 `RunCheckpoint` 并注销 `ActiveRunContextRegistry` 索引，杜绝检查点泄漏或内存驻留。
5. **单次 Handoff 归属清晰**：同批次工具全部结束后才原子切换 `activeAgentId`（旧工具结果归属原 Agent），单 Run 最大 Handoff 深度默认 `4`。
6. **有界终态淘汰**：`RunCoordinator.recentRuns` 仅收纳已达终态（`COMPLETED`/`FAILED`/`CANCELLED`）的 Run；运行中 Run 独立存于 `activeRuns`，绝不发生淘汰滞留。
7. **唯一信念写者**：`DualBrainCoordinator` 是异步推理任务的唯一 `WorkingBeliefState` 写入方（统一使用 `taskId` 作为主键），落盘通过 `BackgroundPool` 防抖异步执行。
8. **乐观锁会话写**：`SessionStore.save(record, expectedVersion)` 采用版本号校验，防止并行观察者与主泳道互相覆盖。

### 4.2 核心 Java 21 契约

```java
package com.yovo.biz_agent.model.run;

public enum LanePolicy {
    INTERRUPT,  // 抢占取消当前 Run 并立刻执行新输入
    STEER,      // 注入在途 Run 的下一推理步
    FOLLOWUP    // 排队等待当前 Run 终态后执行
}

public enum AgentRunState {
    QUEUED, PREPARING, REASONING, RETRY_BACKOFF,
    EXECUTING_TOOLS, AWAITING_APPROVAL, DELEGATING,
    PAUSED, FINALIZING, COMPLETED, FAILED, CANCELLED
}

public record RunBudget(
    int maxReasoningSteps,     // 默认 12
    int maxToolCallsPerRun,    // 默认 24
    int maxHandoffDepth,       // 默认 4
    int maxInputTokens,        // 默认 64_000
    long maxWallTimeMs,        // 默认 120_000L
    long stepTimeoutMs,        // 默认 35_000L
    int maxModelRetries,       // 默认 2
    long retryInitialBackoffMs,// 默认 600L
    long retryMaxBackoffMs     // 默认 8_000L
) {
    public RunBudget clampTo(RunBudget ceiling) { /* 派生子预算防越权膨胀 */ }
}

public record RunCheckpoint(
    String runId,
    String sessionId,
    String activeAgentId,
    AgentRunState state,
    int stepCount,
    int toolCallsUsed,
    int handoffCount,
    @Nullable String pausedReason,
    @Nullable String dynamicContextNote,
    long updatedAtMs
) {}

public interface RunHandle {
    String runId();
    String sessionId();
    AgentRunState state();
    AgentSubscription subscribe(Consumer<RunEvent> listener);
    void cancel(@Nullable String reason);
    boolean pause(@Nullable String reason);
    boolean resume(@Nullable String resumeNote);
    boolean steer(String instruction);
    CompletableFuture<RunResult> awaitCompletion();
}
```
