# 引擎 01：Agent Core（任务生命周期、推理循环与执行调度）

> **所属层**：L2 Agent SDK 编排与执行层（`com.yovo.biz_agent.internal.kernel.core`）  
> **对标标杆**：OpenAI Agents SDK（`Runner` / `Handoff` / `Guardrails`）、Google ADK（`InvocationContext` / `BaseAgent` / Sub-Agent Hierarchy）、Claude Agent SDK（Budget Caps / Hooks / Subagents）、DeepMind Talker-Reasoner（System 1/2）

---

## 一、现状源码审查与核心缺陷诊断

通过逐行审查 `AgentRuntimeCore.java`、`TurnRunner.java`、`TurnExecutionLoop.java`、`DualBrainCoordinator.java`、`ModelRouter.java`、`BackgroundLoopRunner.java`，当前 Agent Core 存在 **5 个结构性薄弱项**：

| # | 源码位置 | 现状问题 | 严重性 |
|---|---|---|---|
| 1 | `TurnRunner` / `RealtimeRunner` / `WorkflowRunner` / `BackgroundLoopRunner` | **执行世界割裂**：文本回合、实时语音、工作流、后台任务各有私有运行态与取消标志，**没有统一的 `AgentRun` 任务对象、统一的 `RunState` 状态机与可级联取消的 `CancellationScope` 树**，父任务取消无法自动终止子工具/子模型流/后台 Reasoner。 | **P0** |
| 2 | `TurnExecutionLoop.java` | **Handoff 与 Reasoner 升级是空壳**：遇到 `ToolOutcome.Handoff` 或 `ToolOutcome.EscalateToReasoner` 时，仅拼装硬编码 JSON `{"handoff":...}` 回传给模型，**从未实际切换目标 Agent 或调度 `DualBrainCoordinator`**（反而仅在 `RealtimeInboundRouter` 中部分接通）。 | **P0** |
| 3 | `TurnExecutionLoop.java` | **缺少 Run 级预算治理（Budget Governor）**：仅靠写死的 `MAX_TOOL_ROUNDS = 8`，缺乏单次 Run 的 **Token 上限、费用/调用次数上限、墙钟超时上限、防死循环重复工具调用检测（Loop Detector）**。 | **P0** |
| 4 | `AgentRuntimeCore.java` / `spi/AgentSpec.java` | **缺失 Sub-Agent 委派机制**：不支持将子智能体作为独立上下文运行（Agent-as-Tool / Isolated Sub-Agent）并汇聚结果，导致复杂任务全部塞在主对话上下文里迅速膨胀。 | **P1** |
| 5 | `ModelRouter.java` | **角色路由与限流冷却缺失**：调用时基本只走 `primaryModelRequirement`，未按 `ModelRole`（`FAST_TALKER` / `DEEP_REASONER` / `COMPACTOR` / `EMBEDDER` / `SAFETY_JUDGE`）自动路由，且熔断器未区分 HTTP `429 Retry-After` 限流冷却与 `5xx` 故障熔断。 | **P1** |

---

## 二、业界标杆对标与架构取舍

| 维度 | 业界标杆做法 | YoAgent Core 吸收与取舍 |
|---|---|---|
| **统一执行上下文** | Google ADK `InvocationContext` 贯穿整个调用树 | 引入 `AgentRunContext`（携带 `runId`/`traceId`/`sessionId`/`CancellationScope`/`BudgetGovernor`/`ModelRoleBindings`），所有引擎统一透传。 |
| **交接与委派** | OpenAI Agents SDK `Handoff`（切换当前对话控制权）+ Claude Agent SDK `Subagent`（隔离上下文子任务） | **同时支持两种原语**：`Handoff` 转移会话主控权（共享历史）；`SubAgent` 派生独立 `childRunId` 与隔离上下文，完成后仅回传压缩结果。 |
| **大小脑协同** | DeepMind Talker-Reasoner 通过 `Shared Belief State` 异步协同 | 将 `DualBrainCoordinator` 统一接入 **Realtime（语音）与 Turn（文本）两条路径**，并将 `WorkingBeliefState` 持久化为会话级检查点。 |
| **执行调度隔离** | OpenClaw 串行泳道 + 独立异步池 | 保留并强化 **4 类隔离执行泳道**：Session Actor 串行泳道（保状态一致性）、Model I/O 池、Tool 读写分级池、Background/Sleep-Time 低优先级池。 |

---

## 三、自底向上分层模块架构图

```mermaid
flowchart TB
    subgraph L4_API["对外门面 (Public API & SPI)"]
        RunApi["RunApi / ConversationApi<br/>submitRun() / cancelRun() / streamEvents()"]
        PluginSpi["AgentPlugin / AgentSpec / SubAgentSpec / LifecycleHook"]
    end

    subgraph L3_COORD["核心协调层 (Run & Cognition Coordinator)"]
        RunCoord["RunCoordinator<br/>Run 注册表 / Session 串行 Actor 泳道 / ChannelArbiter"]
        DualBrain["DualBrainCoordinator<br/>System 1 (快响应) <-> WorkingBeliefState <-> System 2 (慢深思)"]
        SubRunner["SubAgentRunner<br/>隔离上下文子 Run 派生与结果汇聚"]
        HandoffMgr["HandoffRouter<br/>会话主控 Agent 原子切换 + 历史移交"]
    end

    subgraph L2_LOOP["推理循环与调度层 (Reasoning Loop & Execution Scheduler)"]
        Loop["ReasoningLoop (ReAct + Thinking)<br/>Think -> Plan/Tool -> Observe -> LoopCheck -> Synthesize"]
        Budget["BudgetGovernor & LoopDetector<br/>Token/Step/WallTime 上限 + 重复工具调用防呆"]
        CancelTree["CancellationScope (结构化并发取消树)<br/>Parent Run -> Child Stream / Tool / SubAgent"]
        Guard["GuardrailChain<br/>Input / Tool / Output 三阶段安全护栏"]
    end

    subgraph L1_ROUTER["角色模型路由与基础调度 (Role Router & Schedulers)"]
        MRouter["RoleModelRouter<br/>按 ModelRole 匹配 + 429 Retry-After 冷却 + 熔断降级"]
        Lanes["ExecutionLanes<br/>ActorLane / IoPool / ToolPool / BackgroundPool"]
        Telemetry["EventBus + AgentTracer (Span 树)"]
    end

    subgraph L0_PORTS["向下依赖端口 (Internal Ports — 零具体实现耦合)"]
        Ports["ContextPort | ToolPort | MemoryPort | SkillPort | ModelGatewayPort | SessionStore"]
    end

    RunApi --> RunCoord
    PluginSpi --> RunCoord
    RunCoord --> Loop
    RunCoord --> DualBrain
    Loop --> Budget
    Loop --> CancelTree
    Loop --> Guard
    Loop --> SubRunner
    Loop --> HandoffMgr
    SubRunner --> RunCoord
    Loop --> MRouter
    RunCoord --> Lanes
    Loop --> Telemetry
    Loop --> Ports
    MRouter --> Ports
```

---

## 四、核心状态机设计

### 4.1 统一任务生命周期状态机（`AgentRunState`）

无论是一次文本对话、一次实时语音唤醒触发的慢脑推理、一次 Sub-Agent 委派，还是一次后台例程，全部纳入统一的 `AgentRun` 生命周期状态机：

```mermaid
stateDiagram-v2
    [*] --> QUEUED : submitRun() 入 Session Actor 泳道
    QUEUED --> PREPARING : 获得泳道执行权 + 创建 CancellationScope
    QUEUED --> CANCELLED : 排队期间被取消

    PREPARING --> REASONING : InputGuardrail 通过 & ContextEngine 装配完成
    PREPARING --> FAILED : InputGuardrail 阻断 / 上下文装配失败

    REASONING --> EXECUTING_TOOLS : 模型发出 ToolCalls
    REASONING --> DELEGATING : 触发 Handoff / SubAgent / Reasoner 升级
    REASONING --> AWAITING_APPROVAL : 触发需人工确认的动作
    REASONING --> FINALIZING : 模型产出终态回复 (finish=STOP)
    REASONING --> FAILED : 超预算 / 模型不可恢复错误 / LoopDetector 熔断
    REASONING --> CANCELLED : CancellationScope.cancel()

    EXECUTING_TOOLS --> AWAITING_APPROVAL : 任一工具命中 HITL 高危策略
    EXECUTING_TOOLS --> REASONING : 工具结果回写 & 未超预算，进入下一推理步
    EXECUTING_TOOLS --> FAILED : 不可恢复工具失败 / 超预算
    EXECUTING_TOOLS --> CANCELLED : 取消信号

    AWAITING_APPROVAL --> EXECUTING_TOOLS : 用户批准 (ALLOW_ONCE / ALLOW_SESSION)
    AWAITING_APPROVAL --> REASONING : 用户拒绝或审批超时 (注入拒绝原因给模型重规划)
    AWAITING_APPROVAL --> CANCELLED : 会话关闭或主动取消

    DELEGATING --> REASONING : SubAgent/Reasoner 返回结构化结果，或 Handoff 切换新 Agent 继续
    DELEGATING --> FAILED : 子任务失败且不允许降级
    DELEGATING --> CANCELLED : 父取消树级联终止子任务

    FINALIZING --> COMPLETED : OutputGuardrail 通过 + SessionStore/Belief 落盘 + Usage 结算
    FINALIZING --> FAILED : OutputGuardrail 拦截且重生成失败

    COMPLETED --> [*]
    FAILED --> [*]
    CANCELLED --> [*]
```

### 4.2 推理循环内部微状态机（`ReasoningStepState`）与关键不变式

| 状态 / 约束 | 强制不变式（Invariants） |
|---|---|
| **原子取消传播** | 调用 `runHandle.cancel(reason)` 必须沿 `CancellationScope` 树同步取消：在途 HTTP/SSE 模型流、并发 Tool `Future`、以及所有派生的 `childRun`（Sub-Agent / System 2），并保证在 200ms 内收敛至 `CANCELLED`。 |
| **防死循环（LoopDetector）** | 连续 3 步出现相同 `(toolName, normalizedArgsHash)` 或连续 3 次返回同构 `ValidationError` 时，注入系统纠正提示 1 次；若第 4 次仍重复，强制熔断进入 `FINALIZING` 或 `FAILED(LOOP_DETECTED)`。 |
| **预算硬闸门（BudgetGovernor）** | 每轮模型调用前检查 `usedSteps < maxSteps`、`usedTokens < maxRunTokens`、`elapsedMs < maxWallTimeMs`；超限时不再发起新工具调用，触发一次“收尾总结”或直接以 `BUDGET_EXCEEDED` 终止。 |
| **历史原子性** | `REASONING -> EXECUTING_TOOLS` 期间若被取消，已发出的 `assistant(tool_calls)` 必须成对补齐 `tool_result(cancelled)` 或整组回滚，**绝不允许在 `SessionStore` 中留下悬空的 `tool_call_id`**（防止下一轮被 OpenAI/Anthropic 返回 HTTP 400）。 |
| **Handoff 原子边界** | Handoff 仅允许在当前工具轮次完成后执行，切换 `session.activeAgentId = targetAgentId`，重新加载目标 Agent 的 `InstructionProvider` 与 `ToolPolicy`，并记录 `HandoffSpan`（限制单 Run 最大 Handoff 深度 ≤ 4，防乒乓循环）。 |

---

## 五、严格包封装与接口契约（Java 21）

### 5.1 对外暴露最小契约（`api/` & `model/run/`）

```java
// com.yovo.biz_agent.model.run
public enum AgentRunState {
    QUEUED, PREPARING, REASONING, EXECUTING_TOOLS,
    AWAITING_APPROVAL, DELEGATING, FINALIZING,
    COMPLETED, FAILED, CANCELLED
}

public record RunBudget(
    int maxReasoningSteps,      // 默认 12
    int maxToolCallsPerRun,     // 默认 24
    int maxHandoffDepth,        // 默认 4
    int maxInputTokens,         // 默认 64_000
    long maxWallTimeMs          // 默认 120_000L
) {}

public interface RunHandle {
    String runId();
    String sessionId();
    AgentRunState state();
    AgentSubscription subscribe(RunEventListener listener);
    void cancel(String reason);
    CompletableFuture<RunResult> awaitCompletion();
}
```

### 5.2 内部核心封装边界（`internal/kernel/core/`）
- `RunCoordinator`、`ReasoningLoop`、`BudgetGovernor`、`CancellationScope`、`SubAgentRunner`、`HandoffRouter` 全部为**包私有或仅向 `AgentRuntimeCore` 组装暴露**。
- `AgentCore` **严禁**直接 `import` `internal.kernel.context.*`、`internal.kernel.tool.*`、`internal.kernel.memory.*` 的实现类；所有跨引擎交互必须通过 `internal/port/` 接口（`ContextPort`、`ToolPort`、`MemoryPort`、`ModelGatewayPort`）完成。

---

## 六、分阶段重构清单

- **P0**：
  1. 引入 `AgentRun`、`RunHandle`、`AgentRunState`、`CancellationScope` 树与 `BudgetGovernor` + `LoopDetector`，统一收口 `TurnRunner` 与 `BackgroundLoopRunner`。
  2. 在 `TurnExecutionLoop` 中真正接通 `ToolOutcome.Handoff`（通过 `HandoffRouter`）与 `ToolOutcome.EscalateToReasoner`（通过 `DualBrainCoordinator`），彻底删除假 JSON 占位逻辑。
  3. 补齐中断/取消时的悬空 `tool_call_id` 原子清理保护。
- **P1**：
  1. 实现 `SubAgentRunner`（支持隔离上下文委派、并发子任务扇出与取消级联）。
  2. 升级 `ModelRouter` 为 `RoleModelRouter`，按 `ModelRole` 精确选型，并区分 `429 Retry-After` 限流冷却窗口与 `5xx` 熔断器。
- **P2**：
  1. 接入全链路 `AgentRunContext` 级 Span 导出与多维度成本/延迟自适应路由策略。
