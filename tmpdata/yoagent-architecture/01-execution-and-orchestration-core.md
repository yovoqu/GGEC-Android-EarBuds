# 01 执行与编排核心（Execution & Orchestration Core）

> **所属层**：L1 YoAgent Harness（`com.yovo.biz_agent.internal.kernel.core`）  
> **设计原则**：全通道统一执行核 · 单会话串行泳道 · 物理隔离线程池 · 结构化并发取消树 · 双脑异步协同

---

## 一、模块定位与职责边界

执行与编排核心是整个 YoAgent Harness 的中枢调度器，**统一承接文本回合、实时语音委派、子智能体任务、后台定时任务与主动关怀脉冲的推理执行**：

- **唯一执行路径**：所有非实时媒体帧的推理回合全部经由 `RunCoordinator` → `SessionLaneQueue` → `ReasoningLoop` 执行，确保预算治理、死循环熔断、护栏校验、取消传播、HITL 审批与首字前 Failover 在所有通道上 100% 一致。
- **双原语协同**：同时提供转移主控权的 **`HandoffRouter`**（共享会话历史）与上下文隔离的 **`SubAgentRunner`**（派生独立 `childRunId` 并回传压缩结论）。
- **大小脑解耦**：通过 **`DualBrainCoordinator`** 连接低延迟 System 1（快响应）与深度推理 System 2（慢思考），以持久化 `WorkingBeliefState` 为共享信念板。
- **跨引擎解耦**：仅依赖 `internal/port/*`（`ContextPort`、`ToolPort`、`MemoryPort`、`SkillPort`、`ModelGatewayPort`、`SessionStore`、`GuardrailPort`）。

---

## 二、总体分层架构与隔离线程池拓扑

### 2.1 核心模块架构图

```mermaid
flowchart TB
    subgraph L4_API["对外门面 (Public API)"]
        RunApi["RunApi (submitRun / cancelRun / resolveApproval / streamEvents)"]
        ConvApi["ConversationApi (统一映射为 Session 级 Run 提交)"]
    end

    subgraph L3_COORD["协调与泳道层 (Coordination & Lane Serialization)"]
        Coord["RunCoordinator\n(Run 注册表 / 有界 Recent LRU / 审批路由表)"]
        Lane["SessionLaneQueue\n(单会话串行写者 / INTERRUPT | STEER | FOLLOWUP)"]
        Handoff["HandoffRouter\n(原子主控切换 / 深度上限 / 摘要与状态增量移交)"]
        SubMgr["SubAgentRunner\n(上下文隔离子 Run / 预算派生 / 审批上浮注册 / 深度守卫)"]
        Dual["DualBrainCoordinator\n(System 1 <-> WorkingBeliefState <-> System 2 唯一写者)"]
    end

    subgraph L2_LOOP["推理循环与治理层 (Reasoning & Governance)"]
        Loop["ReasoningLoop\n(Assemble -> Infer -> ToolBatch -> Observe -> Synthesize)"]
        Budget["BudgetGovernor\n(步数/工具数/Token/墙钟/费用上限 + deriveChildBudget)"]
        LoopDet["LoopDetector\n(重复参数哈希 + 连续校验失败熔断)"]
        Cancel["CancellationScope\n(父子级联取消树 + 200ms 优雅收敛)"]
        Guard["GuardrailPort\n(INPUT / TOOL / OUTPUT 三阶段 + sanitizedText 回流)"]
    end

    subgraph L1_ROUTER["路由与观测层"]
        MRouter["RoleModelRouter\n(5 角色槽选型 + 429 冷却 + 5xx 熔断 + 首字前 Failover)"]
        Tracer["AgentTracer + EventBus (TraceId / SpanId 树)"]
    end

    subgraph L0_PORTS["依赖端口 (Internal Ports)"]
        Ports["ContextPort | ToolPort | MemoryPort | SkillPort | ModelGatewayPort | SessionStore"]
    end

    RunApi --> Coord
    ConvApi --> Coord
    Coord --> Lane --> Loop
    Loop --> Budget
    Loop --> LoopDet
    Loop --> Cancel
    Loop --> Guard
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

### 3.1 统一任务生命周期状态机（`AgentRunState` — 10 态）

```mermaid
stateDiagram-v2
    [*] --> QUEUED : submitRun() 入 SessionLaneQueue

    QUEUED --> PREPARING : 获得会话泳道执行权 + 创建 CancellationScope
    QUEUED --> CANCELLED : 排队期收到取消或被 INTERRUPT 抢占

    PREPARING --> REASONING : InputGuardrail 通过(含 sanitizedText 回流) + ContextPort 装配完成
    PREPARING --> FAILED : InputGuardrail 阻断 / 全局关闭 / 离线 / 装配失败
    PREPARING --> CANCELLED : 取消信号

    REASONING --> EXECUTING_TOOLS : 模型发出 ToolCalls 且未超步数/工具预算
    REASONING --> DELEGATING : 触发 Handoff / SubAgent / System 2 升级
    REASONING --> FINALIZING : finish=STOP 或触发软预算收尾总结
    REASONING --> FAILED : 硬预算耗尽 / LoopDetector 熔断 / 全候选端点不可用
    REASONING --> CANCELLED : CancellationScope.cancel()

    EXECUTING_TOOLS --> AWAITING_APPROVAL : 任一工具命中 Sentinel HITL 挂起
    EXECUTING_TOOLS --> REASONING : 全部批次完成且结果原子配对落盘
    EXECUTING_TOOLS --> FAILED : 不可恢复错误或预算耗尽
    EXECUTING_TOOLS --> CANCELLED : 取消信号 + 清理悬空 tool_call_id

    AWAITING_APPROVAL --> EXECUTING_TOOLS : 批准(ALLOW_ONCE/ALLOW_SESSION) -> 执行当前与 remainingCalls
    AWAITING_APPROVAL --> REASONING : 拒绝/DENY_ALWAYS/超时(自动安全拒签) -> 注入拒绝原因供重规划
    AWAITING_APPROVAL --> CANCELLED : 取消信号 -> 注销票据 + 原子清理悬空 tool_call_id

    DELEGATING --> REASONING : Handoff 切换完成 / SubAgent 或 System 2 返回结构化结果
    DELEGATING --> FAILED : 委托失败且不可降级
    DELEGATING --> CANCELLED : 父取消树级联终止子任务

    FINALIZING --> COMPLETED : OutputGuardrail 通过 + SessionStore 乐观锁提交 + Usage 结算
    FINALIZING --> FAILED : OutputGuardrail 阻断且重生成耗尽

    COMPLETED --> [*]
    FAILED --> [*]
    CANCELLED --> [*]
```

### 3.2 会话泳道并发裁决状态机（`SessionLaneQueue`）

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

### 3.3 双脑异步协同状态机（`DualBrainTask`）

```mermaid
stateDiagram-v2
    [*] --> ESCALATED : System 1 调用 escalate_to_reasoner 或复杂意图路由
    ESCALATED --> THINKING_S2 : BackgroundPool 领取任务 (绑定 DEFAULT_REASONER + ReasoningConfig.HIGH)
    THINKING_S2 --> AWAITING_TOOL_S2 : System 2 发起只读检索/分析工具
    AWAITING_TOOL_S2 --> THINKING_S2 : 工具返回结果
    THINKING_S2 --> INSIGHT_READY : 完成推理 -> 单一写者更新 WorkingBeliefState (insightId=taskId)
    THINKING_S2 --> FAILED_S2 : 超时/取消/预算耗尽 -> 取消底层订阅并记录失败状态
    INSIGHT_READY --> DELIVERED : 推送至当前活跃通道 (语音/文本) 或记入延迟事件
    DELIVERED --> CONSUMED : 调用 consumeInsight(taskId) 标记已消费，释放信念槽位
    CONSUMED --> [*]
    FAILED_S2 --> [*]
```

---

## 四、关键不变量与 Java 21 接口契约

### 4.1 核心运行不变量
1. **历史原子配对**：在 `EXECUTING_TOOLS` 或 `AWAITING_APPROVAL` 期间发生取消时，已提交的 `assistant(tool_calls)` 必须在同一事务中补齐 `tool_result(cancelled)` 或整组回滚；删除单条 `TOOL` 消息时联动清理对应 `ToolInvocation`。
2. **完整剩余批次续跑**：单轮工具批次在某写屏障工具处挂起审批后，`SuspendedRunState` 必须持久化保存 `collectedOutputs`、`pendingTickets` 与 `remainingCalls`；审批完成后循环续派全部 `remainingCalls`。
3. **子代理预算与深度硬界**：`SubAgentRunner` 必须通过 `BudgetGovernor.deriveChildBudget(parentRemaining)` 派生严格收紧的子预算，强制限制最大嵌套深度（默认 `maxSubAgentDepth = 3`），并将子代理的 `ApprovalBridge` 注册到 `RunCoordinator` 全局路由表。
4. **单次 Handoff 归属清晰**：同批次工具全部结束后才原子切换 `activeAgentId`（旧工具结果归属原 Agent），单 Run 最大 Handoff 深度默认 `4`。
5. **有界终态淘汰**：`RunCoordinator.recentRuns` 仅收纳已达终态（`COMPLETED`/`FAILED`/`CANCELLED`）的 Run；运行中 Run 独立存于 `activeRuns`，绝不发生淘汰滞留。
6. **唯一信念写者**：`DualBrainCoordinator` 是异步推理任务的唯一 `WorkingBeliefState` 写入方（统一使用 `taskId` 作为主键），落盘通过 `BackgroundPool` 防抖异步执行。
7. **乐观锁会话写**：`SessionStore.save(record, expectedVersion)` 采用版本号校验，防止并行观察者与主泳道互相覆盖。

### 4.2 核心 Java 21 契约

```java
package com.yovo.biz_agent.model.run;

public enum LanePolicy {
    INTERRUPT,  // 抢占取消当前 Run 并立刻执行新输入
    STEER,      // 注入在途 Run 的下一推理步
    FOLLOWUP    // 排队等待当前 Run 终态后执行
}

public enum AgentRunState {
    QUEUED, PREPARING, REASONING, EXECUTING_TOOLS,
    AWAITING_APPROVAL, DELEGATING, FINALIZING,
    COMPLETED, FAILED, CANCELLED
}

public record RunBudget(
    int maxReasoningSteps,     // 默认 12
    int maxToolCallsPerRun,    // 默认 24
    int maxHandoffDepth,       // 默认 4
    int maxSubAgentDepth,      // 默认 3
    int maxInputTokens,        // 默认 64_000
    long maxWallTimeMs         // 默认 120_000L
) {}

public interface RunHandle {
    String runId();
    String sessionId();
    AgentRunState state();
    AgentSubscription subscribe(RunEventListener listener);
    void cancel(String reason);
    void steer(String steeringContent);
    CompletableFuture<RunResult> awaitCompletion();
}
```
