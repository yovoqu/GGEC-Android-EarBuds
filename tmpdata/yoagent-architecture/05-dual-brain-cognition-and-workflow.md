# 模块 05：大小脑双认知协同、后台循环与工作流引擎架构设计

> **包路径**：`com.yovo.biz_agent.model.cognition`、`com.yovo.biz_agent.internal.kernel.cognition`、`com.yovo.biz_agent.internal.kernel.background`、`com.yovo.biz_agent.internal.kernel.workflow`  
> **设计灵感**：DeepMind *Talker-Reasoner*（System 1/2 + Shared Belief State）+ Letta *Sleep-Time Compute* + LangGraph *Checkpointed StateGraph*

---

## 一、为什么需要正式的「大小脑（Dual-Brain）」子系统？

在实时多模态 Personal Agent 中，**低延迟对话流畅度**与**高智商多步推理/记忆整理**存在天然物理矛盾：
- **小脑 / System 1（Talker — `RealtimeRunner`）**：毫秒级响应、掌控语音轮次与打断、维持自然交流节奏、执行 `<50ms` 反射工具；但上下文窗口紧凑（4K 级）、不适合跑 5 轮工具调研或深度规划。
- **大脑 / System 2（Reasoner — `DualBrainCoordinator` + `TurnExecutionLoop` + `BackgroundLoopRunner` + `WorkflowRunner`）**：可使用高推理能力模型（`ModelRole.REASONER`）、支持独立隔离上下文窗口（Context Isolation）、可执行多步 ReAct 工具链与持久化状态图工作流、后台运行 Sleep-Time 记忆巩固。
- **连接桥梁 — 共享信念板（`WorkingBeliefState`）**：大小脑不互相锁死等待，而是通过结构化、版本化、线程安全的 `WorkingBeliefState` 异步同步当前意图、在途后台任务、近期感知摘要与待传达洞察。

---

## 二、大小脑协同架构与时序图

```mermaid
sequenceDiagram
    participant U as 用户
    participant S1 as System 1 (Talker)<br/>RealtimeRunner
    participant B as WorkingBeliefState<br/>(共享信念板)
    participant D as DualBrainCoordinator<br/>(大小脑协调器)
    participant S2 as System 2 (Reasoner)<br/>BackgroundLoop + ModelRole.REASONER
    participant P as ProactivityEngine<br/>(主动触达门控)

    U->>S1: 复杂需求("对比我上周记录的三个方案并给出行动计划")
    S1->>D: escalateGoal(sessionId, agentId, goal, urgency=7)
    D->>B: upsertTask(taskId, RUNNING, goal)
    D->>S2: 异步派发独立上下文推理 (ioExecutor)
    D-->>S1: 立即返回 {accepted:true, taskId, status:"running_in_background"}
    S1-->>U: 立即自然口头反馈："好的，我在后台帮你梳理对比，整理好就告诉你"

    Note over U,S1: System 1 保持零阻塞，用户可继续闲聊或进入静默陪伴

    S2->>S2: 独立上下文加载 Core/Semantic Memory + 多步工具推理
    S2-->>D: onReasonerCompleted(taskId, structuredSummary)
    D->>B: markTaskCompleted(taskId, summary) + addPendingInsight(insight, urgency)
    D->>P: evaluate(ProactiveEvent(taskId, urgency))

    alt 允许主动触达 (非免打扰 & 冷却已过 / urgency >= 8)
        P-->>S1: 注入系统洞察并触发自然主动播报
        S1->>B: consumeInsight(insightId)
        S1-->>U: "刚才帮你对比完三个方案了，核心建议是……"
    else 冷却/免打扰期
        P-->>D: 抑制打断，静默保留在 WorkingBeliefState & 写入 Episodic Memory
        Note over U,S1: 下次用户开口时，ContextAssembler 自动带入 <working_belief> 自然承接
    end
```

---

## 三、核心契约设计（纯 Java 21）

### 3.1 共享信念板模型（`com.yovo.biz_agent.model.cognition`）

```java
/** 大小脑共享工作信念板的不可变只读快照（注入 PromptComposer 的 Zone C 动态区）。 */
public record WorkingBeliefSnapshot(
        long version,
        @NonNull List<ActiveTaskBrief> runningTasks,
        @NonNull List<InsightItem> pendingInsights,
        @NonNull List<String> recentPerceptionNotes,
        long updatedAtMs) {

    public record ActiveTaskBrief(
            @NonNull String taskId,
            @NonNull String goal,
            @NonNull String status,
            long updatedAtMs) {}

    public record InsightItem(
            @NonNull String insightId,
            @NonNull String source,
            @NonNull String summary,
            int urgency,
            long createdAtMs) {}

    public static final WorkingBeliefSnapshot EMPTY =
            new WorkingBeliefSnapshot(0L, List.of(), List.of(), List.of(), 0L);

    public boolean isEmpty() {
        return runningTasks.isEmpty() && pendingInsights.isEmpty() && recentPerceptionNotes.isEmpty();
    }
}
```

### 3.2 `WorkingBeliefState`（`internal.kernel.cognition`）

- 线程安全（内部同步锁 + 有界容量：最多保留 `8` 个任务、`6` 条未消费洞察、`5` 条近期感知笔记），每次变更自增 `version`。
- 提供 `renderCompactPromptSection()` 生成紧凑、无冗余的 `<working_belief trust="data_only">` 块，严格控制 Token 占用（`<= 250 tokens`）。

### 3.3 `DualBrainCoordinator` 任务状态机

```mermaid
stateDiagram-v2
    [*] --> QUEUED : escalateGoal() / submitAsyncTool()
    QUEUED --> RUNNING : ioExecutor picks up task\n(WorkingBeliefState -> RUNNING)
    RUNNING --> COMPLETED : ModelRole.REASONER / Tool returns summary\n(WorkingBeliefState -> COMPLETED + PendingInsight)
    RUNNING --> FAILED : timeout / model error / exception\n(WorkingBeliefState -> FAILED)
    COMPLETED --> DELIVERED_PROACTIVE : ProactivityEngine ALLOW -> System 1 announces\n(consumeInsight)
    COMPLETED --> STORED_PASSIVE : ProactivityEngine SUPPRESS -> persist to Episodic\n(retained in Belief for next user turn)
    FAILED --> STORED_PASSIVE : record failure note in Belief
    DELIVERED_PROACTIVE --> [*]
    STORED_PASSIVE --> [*]
```

---

## 四、确定性工作流状态机（`WorkflowRunner` — LangGraph 模式）

用于执行需要**多阶段确定性顺序、断点落盘与人工审批暂停恢复**的 System 2 长流程（例如 `MemoryCuratorPlugin` 的 `scan_episodes -> consolidate_facts -> compact_vault` 或未来复杂自动化例程）：

```mermaid
stateDiagram-v2
    [*] --> RUNNING_NODE : launch(plugin, inputs) / resume(runId, approvalDelta)
    RUNNING_NODE --> CHECKPOINT_SAVED : StepResult.Next(nextNodeId, stateDelta)\n-> CheckpointStore.save()
    CHECKPOINT_SAVED --> RUNNING_NODE : step < MAX_STEPS(32)
    RUNNING_NODE --> PAUSED_HITL : StepResult.AwaitApproval(resumeNodeId, summary)\n-> CheckpointStore.save() & emit event
    PAUSED_HITL --> RUNNING_NODE : workflows().resume(runId, approvalDelta)
    RUNNING_NODE --> COMPLETED : StepResult.Complete\n-> CheckpointStore.delete(runId)
    RUNNING_NODE --> FAILED : StepResult.Fail / NodeException / MAX_STEPS exceeded
    COMPLETED --> [*]
    FAILED --> [*]
```

### 定时心跳与 Sleep-Time 调度（`BackgroundLoopRunner`）
- 维护注册的 `RoutineSpec`（如 30 分钟一次的 `routine.memory_consolidation`）。
- 触发时若目标插件提供 `WorkflowGraph`，直接交由 `WorkflowRunner.launch(...)` 在后台异步执行，零干扰前台语音与文本会话；否则发出 `EndpointTrigger.ProactiveEvent` 走 `ProactivityEngine` 评估。
