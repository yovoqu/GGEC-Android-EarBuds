# 引擎 07：Workflow Engine（多步骤状态图编排、断点续跑与补偿事务）

> **所属层**：L2 Agent SDK 编排与执行层（`com.yovo.biz_agent.internal.kernel.workflow`）  
> **对标标杆**：LangGraph（Pregel Superstep 状态图 + 条件路由 + 并行扇出扇入 + `interrupt()`/`Command(resume=...)` + Checkpointer）、Google ADK（`Sequential` / `Parallel` / `Loop` 组合式工作流）、Temporal / Saga Pattern（节点重试 + 补偿回滚）

---

## 一、现状源码审查与核心缺陷诊断

逐行审查 `WorkflowRunner.java`（仅 234 行）、`spi/WorkflowGraph.java`、`FileCheckpointStore.java` 后，发现当前 Workflow Engine 处于**极简玩具级状态（25 / 100 分）**：

| # | 源码位置 | 现状问题 | 严重性 |
|---|---|---|---|
| 1 | `WorkflowRunner.java` | **仅支持单线程线性循环**：核心就是一个 `for (int step = 0; step < MAX_STEPS; step++)` 顺序跳转；**不支持并行分支（Parallel Fan-Out / Fan-In Join）、不支持声明式条件边图校验、不支持子工作流嵌套**。 | **P1** |
| 2 | `WorkflowRunner.java:stringifyState()` | **严重数据破坏 Bug**：持久化 Checkpoint 时把状态 Map 里的所有 Value 强行做 `String.valueOf(v)` 序列化！一旦节点状态包含嵌套 JSON 对象、数组、布尔值或数值，断点恢复后类型全部损坏变成乱码字符串。 | **P0/P1** |
| 3 | `spi/WorkflowGraph.java` | **节点能力被阉割**：`WorkflowContext` 只暴露了 `MemoryApi`，节点**既不能调用 LLM（`ModelGatewayPort`）、也不能调用工具（`ToolPort`）、更不能委派 Sub-Agent**，导致无法编排任何真正有用的多步骤 Agent 任务！ | **P1** |
| 4 | `WorkflowRunner.java` | **`AwaitApproval` 与 HITL 体系完全脱节**：节点返回 `AwaitApproval` 后只是停在本地 Checkpoint 文件里，**没有向 `AgentRuntimeSnapshot` / `GovernanceApi` 发射 `PendingApproval` 审批票据**，UI 根本不知道工作流卡在等待人类审批！ | **P1** |
| 5 | `WorkflowRunner.java` | **缺少工业级容错与生命周期控制**：没有节点级超时与指数退避重试、没有失败补偿（Saga Compensation）、没有运行中取消 API（`cancel(runId)`）、没有实时节点进度事件流、也没有历史运行查询与时间旅行重放。 | **P1/P2** |

---

## 二、业界标杆融合设计：轻量 Pregel Superstep + Saga 事务模型

既吸收 **LangGraph** 的强确定性状态图、Superstep 检查点与一等 `interrupt()` 恢复语义，又避免服务端重型框架体量，用纯 Java 21 打造移动端可用的工业级编排内核：

1. **五类一等节点原语（First-Class Node Types）**：
   - `TaskNode`：纯逻辑/数据变换/条件判定节点。
   - `LlmNode`：结构化 LLM 推理节点（支持指定 `ModelRole`、Prompt 模板与 JSON Schema 结构化输出）。
   - `ToolNode`：确定性工具调用节点（自动走 Tool Engine 的校验、熔断与 HITL 治理）。
   - `SubAgentNode` / `SubWorkflowNode`：委派子智能体或嵌套子工作流（共享 `CancellationScope`）。
   - `ParallelForkNode` + `JoinBarrierNode`：并行扇出执行多个分支，支持 `WAIT_ALL` / `WAIT_ANY` / `QUORUM(k)` 汇聚，配合**显式 `StateReducer`** 合并各分支状态更新（杜绝并发写覆盖！）。
2. **一等 `interrupt()` 与 `Command.resume()`**：任意节点内部（或经由 `ToolNode` 触发的 HITL）均可抛出结构化 `WorkflowInterrupt(ticketId, payload, schema)`，引擎立即原子落盘 Superstep Checkpoint 并向 `GovernanceApi` 发布 `PendingApproval`；人工批复后，调用 `resume(runId, Command.resume(decision))` 精准从中断节点续跑。
3. **节点级重试 + Saga 补偿栈**：支持为关键副作用节点声明 `RetryPolicy(maxAttempts, backoffMs)` 与 `CompensationHandler`；当下游不可恢复失败触发回滚策略时，引擎按已成功节点的逆序执行补偿动作。

---

## 三、自底向上分层模块架构图

```mermaid
flowchart TB
    subgraph L4_API["对外接口与声明式 DSL (WorkflowApi & SPI)"]
        WApi["WorkflowApi<br/>start(graphId, input) / resume(runId, cmd) / cancel(runId)<br/>getRunSnapshot(runId) / listRuns() / subscribeRunEvents(runId)"]
        DSL["WorkflowGraphBuilder DSL<br/>addNode() / addEdge() / addConditionalEdge() / addParallelBranch()<br/>setReducer(key, StateReducer) / withRetry() / withCompensation()"]
    end

    subgraph L3_ENGINE["图编译与 Superstep 调度引擎 (Pure Java 21)"]
        Validator["GraphValidator (编译期静态校验)<br/>检查入口/出口/孤立节点/无界死循环告警/并行 Join 配对"]
        Scheduler["SuperstepScheduler<br/>逐 Superstep 推进活跃节点集合 + 并发分支线程池 + CancellationScope"]
        Reducer["TypedStateReducerEngine<br/>类型安全 JSON 状态树 + 分支更新合并 (Replace / AppendList / MergeMap)"]
        Saga["RetryAndSagaController<br/>节点超时/重试退避 + 补偿栈逆序回滚"]
        HitlBridge["WorkflowInterruptBridge<br/>WorkflowInterrupt <-> GovernanceApi PendingApproval 双向绑定"]
    end

    subgraph L2_CHECKPOINT["持久化检查点与回放层 (Durable Checkpointer)"]
        Codec["TypedJsonCheckpointCodec<br/>保留 String/Number/Boolean/List/Map/JsonObject 强类型，彻底废除 String.valueOf()"]
        CpStore["CheckpointStore (SQLite / Atomic File)<br/>按 (runId, superstep) 存全量增量快照，支持崩溃恢复与时间旅行"]
    end

    subgraph L1_RUNTIME_PORTS["节点执行上下文端口 (WorkflowRuntimePorts)"]
        RPorts["ModelGatewayPort | ToolPort | MemoryPort | SubAgentPort | EventBus"]
    end

    WApi --> Scheduler
    DSL --> Validator --> Scheduler
    Scheduler --> Reducer
    Scheduler --> Saga
    Scheduler --> HitlBridge
    Scheduler --> Codec --> CpStore
    Scheduler --> RPorts
```

---

## 四、核心状态机设计

### 4.1 工作流运行实例状态机（`WorkflowRunState`）

```mermaid
stateDiagram-v2
    [*] --> CREATED : start(graphId, typedInput) + GraphValidator 通过

    CREATED --> RUNNING : 落盘 Superstep #0 Checkpoint -> 调度入口节点

    RUNNING --> RUNNING : 当前 Superstep 全部活跃节点完成 -> StateReducer 合并 -> 落盘 Superstep #N -> 计算下一跳边
    RUNNING --> SUSPENDED_FOR_INPUT : 节点触发 WorkflowInterrupt (审批/表单确认) -> 发布 PendingApproval 并落盘
    RUNNING --> COMPENSATING : 节点重试耗尽失败且启用 Saga 回滚策略
    RUNNING --> FAILED : 节点不可恢复失败且无补偿策略 / 超出 maxSupersteps
    RUNNING --> CANCELLED : cancel(runId) 触发 CancellationScope 级联中断

    SUSPENDED_FOR_INPUT --> RUNNING : 收到 resume(runId, Command.resume(payload)) -> 注入恢复值续跑
    SUSPENDED_FOR_INPUT --> COMPENSATING : 审批拒绝或超时且要求回滚前序副作用
    SUSPENDED_FOR_INPUT --> CANCELLED : 审批拒绝(无需回滚)或主动取消

    COMPENSATING --> COMPENSATED : 逆序补偿栈全部成功执行
    COMPENSATING --> FAILED : 补偿执行失败 (标记需人工介入 COMPENSATION_FAILED)

    RUNNING --> COMPLETED : 到达 END 终态节点 -> 落盘终态输出与 Telemetry 摘要

    COMPLETED --> [*]
    COMPENSATED --> [*]
    FAILED --> [*]
    CANCELLED --> [*]
```

### 4.2 单节点执行微状态机（`WorkflowNodeState`）

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> EXECUTING : Superstep 调度器分配执行
    EXECUTING --> RETRY_WAIT : 捕获可重试异常且 attempt < maxAttempts
    RETRY_WAIT --> EXECUTING : 退避计时到期
    EXECUTING --> INTERRUPTED : 抛出 WorkflowInterrupt (等待外部 resume)
    INTERRUPTED --> EXECUTING : 注入 resumeValue 重入该节点
    EXECUTING --> SUCCEEDED : 输出 StatePatch (若声明补偿器则压入 Saga 栈)
    EXECUTING --> FAILED : 超时 / 不可重试异常 / 重试耗尽
    EXECUTING --> CANCELLED : CancellationScope 触发
```

---

## 五、严格包封装与接口契约（Java 21）

```java
// com.yovo.biz_agent.model.workflow
public enum WorkflowRunState {
    CREATED, RUNNING, SUSPENDED_FOR_INPUT,
    COMPENSATING, COMPENSATED, COMPLETED, FAILED, CANCELLED
}

public record WorkflowStateSnapshot(
    String runId,
    String graphId,
    int superstep,
    WorkflowRunState state,
    Set<String> activeNodeIds,
    Map<String, Object> typedState,  // 仅允许 JSON 兼容强类型（String/Number/Boolean/List/Map）
    @Nullable String pendingInterruptId,
    long updatedAtMs
) {}

public record NodeRetryPolicy(
    int maxAttempts,         // 默认 1（不重试）
    long initialBackoffMs,   // 默认 500ms
    double multiplier,       // 默认 2.0
    long nodeTimeoutMs       // 默认 30_000L
) {}

// com.yovo.biz_agent.spi
public interface WorkflowExecutionContext {
    String runId();
    int superstep();
    Map<String, Object> state();
    CancellationToken cancellationToken();
    ModelGatewayPort models();
    ToolPort tools();
    MemoryApi memory();
    SubAgentPort subAgents();
    <T> T interrupt(String prompt, @Nullable String inputSchemaJson);
}
```

### 关键不变式
1. **类型保真不变式**：`TypedJsonCheckpointCodec` 写入与读回 `typedState` 必须保证 `Boolean`、`Long`/`Double`、`List`、`Map` 精确还原，彻底根除旧代码 `stringifyState()` 导致的数据损坏。
2. **并行写冲突免疫**：并行分支节点**禁止直接原地修改共享 `state`**；必须返回不可变 `StatePatch`，由 `JoinBarrierNode` 统一通过预注册的 `StateReducer`（如 `ListAppendReducer`、`LastWriteWinsReducer`、自定义合并器）归约，保证确定性可重放。
3. **幂等中断重入**：节点在 `interrupt()` 之前若存在副作用，必须将副作用拆分到独立前驱节点，确保中断恢复重入该节点时具备幂等性。

---

## 六、分阶段重构清单

- **P0/P1（彻底替换简陋线性循环）**：
  1. 彻底移除 `WorkflowRunner.stringifyState()`，实现强类型 `TypedJsonCheckpointCodec` 与按 Superstep 索引的 `CheckpointStore`。
  2. 重写 `WorkflowExecutionContext`，完整注入 `ModelGatewayPort`、`ToolPort`、`MemoryApi`、`SubAgentPort`、`CancellationToken`。
  3. 实现 `GraphValidator` + `SuperstepScheduler`（支持顺序、条件路由、循环计数上限、并行扇出/扇入与 `StateReducer`）。
  4. 打通 `WorkflowInterruptBridge` 与 `GovernanceApi` 的 `PendingApproval` 双向联动，补齐 `cancel(runId)` 与运行事件订阅流。
- **P2（Saga 与时间旅行）**：
  1. 实现节点级 `NodeRetryPolicy` 与 `RetryAndSagaController` 逆序补偿回滚。
  2. 支持按历史 `superstep` 恢复/分叉调试（Time-Travel Replay）及嵌套子工作流。
