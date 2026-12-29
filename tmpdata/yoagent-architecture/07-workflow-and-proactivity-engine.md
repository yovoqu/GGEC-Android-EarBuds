# 07 工作流与双轨主动性引擎（Workflow & Proactivity Engine）

> **所属层**：L1 YoAgent Harness（`com.yovo.biz_agent.internal.kernel.workflow`）  
> **设计原则**：唯一 `SuperstepWorkflowEngine` · 强类型检查点保真 · 并行中断无损恢复 · 双路径 Saga 补偿 · 双轨主动性（Heartbeat + Cron）

---

## 一、模块定位与职责边界

本引擎提供全平台**确定性长时任务编排**与**主动性时间驱动调度**两项核心基座能力：

1. **统一工作流引擎（`SuperstepWorkflowEngine`）**：承载所有需要多步编排、并行扇出/扇入、条件路由、受限循环、人工审批挂起恢复（`interrupt()` / `Command.resume()`）与 Saga 逆序补偿的后台与交互工作流（包括记忆夜间巩固、晨报生成、复杂多步个人任务）。
2. **双轨主动性引擎（`ProactivityEngine`）**：
   - **轨道 A：`HeartbeatScheduler`（环境感知脉冲）**：低成本周期唤醒，在共享信念视角下评估检查清单，无高价值信号时返回 **`HEARTBEAT_OK`** 静默丢弃。
   - **轨道 B：`CronScheduler`（隔离定时任务）**：按精确定时规则在**独立隔离会话 + 默认 Read-Only 沙箱**中执行长任务（如每日晨报、会议前简报），完成后经统一投递网关触达用户。

---

## 二、总体分层架构图

```mermaid
flowchart TB
    subgraph L4_API["对外控制面 (WorkflowApi & ProactivityApi)"]
        WApi["WorkflowApi\nregisterGraph / startGraph / resumeGraph / cancelGraph\ngetRunSnapshot / listRuns / subscribeRunEvents"]
        PApi["ProactivityApi\nregisterHeartbeat / registerCron / unregister / triggerNow / setPolicy"]
    end

    subgraph L3_WF["统一 Pregel Superstep 工作流内核"]
        Validator["GraphValidator (静态图校验: 入口/出口/不可达/Join 配对/循环上界)"]
        Scheduler["SuperstepScheduler (运行于 OrchestrationPool · 按 runId 串行锁)"]
        Reducer["TypedStateReducerEngine (Replace / AppendList / MergeMap)"]
        Saga["RetryAndSagaController (重试退避 + 失败/取消双路径逆序补偿 + 单补偿超时)"]
        IntBridge["WorkflowInterruptBridge (与 GovernanceApi 双向绑定 + 取消原子清票据)"]
        Codec["TypedJsonCheckpointCodec (类型标签保真: Integer/Long/Double/Boolean/List/Map)"]
        Store["DurableWorkflowCheckpointStore (原子文件 / SQLite 可插拔)"]
    end

    subgraph L3_PRO["双轨主动性调度层 (TimerWheel 仅投递 -> BackgroundPool 执行)"]
        HB["HeartbeatScheduler\n(周期脉冲 + skipWhenBusy + HEARTBEAT_OK 静默抑制)"]
        Cron["CronScheduler\n(定时隔离会话 + Read-Only 沙箱 + 统一投递网关)"]
        Arbiter["ProactivityArbiter\n(动态时区免打扰 / 冷却 / 小时预算 / 暂停态与活跃通话绝对抑制)"]
    end

    subgraph L1_PORTS["运行时能力端口 (共享 CancellationScope)"]
        Ports["ModelGatewayPort (可取消订阅) | ToolPort (真实策略/HITL/取消) | MemoryPort | SubAgentPort"]
    end

    WApi --> Scheduler
    Validator --> Scheduler
    Scheduler --> Reducer
    Scheduler --> Saga
    Scheduler --> IntBridge
    Scheduler --> Codec --> Store
    Scheduler --> Ports
    PApi --> HB & Cron
    HB & Cron --> Arbiter
    Cron --> Scheduler
```

---

## 三、核心状态机设计

### 3.1 工作流运行实例状态机（`WorkflowRunState`）

```mermaid
stateDiagram-v2
    [*] --> CREATED : startGraph(graphId, typedInput) + GraphValidator 通过

    CREATED --> RUNNING : 原子落盘 Superstep 0 Checkpoint -> 入 OrchestrationPool

    RUNNING --> RUNNING : 本步活跃节点完成 -> StateReducer 合并 -> 落盘快照 -> 计算下一跳边
    RUNNING --> SUSPENDED_FOR_INPUT : 任一节点(或并行分支)触发 WorkflowInterrupt\n保存 completedBranchPatches + pendingBranchIds + interruptCursor
    RUNNING --> COMPENSATING : 重试耗尽失败 且 启用 Saga 回滚
    RUNNING --> FAILED : 不可恢复失败且未启用 Saga / 超出 maxSupersteps
    RUNNING --> COMPENSATING : cancelGraph(runId) 且 启用 Saga 且补偿栈非空
    RUNNING --> CANCELLED : cancelGraph(runId) 且无待补偿副作用

    SUSPENDED_FOR_INPUT --> RUNNING : 按 runId 加锁原子切回 RUNNING -> 注入 resumeValue\n重入中断节点并延续未完成兄弟分支直至 JoinBarrier
    SUSPENDED_FOR_INPUT --> COMPENSATING : 审批拒绝/超时 且 要求回滚
    SUSPENDED_FOR_INPUT --> CANCELLED : 审批拒绝(无回滚) 或 取消 (原子注销 pendingApprovals)

    COMPENSATING --> COMPENSATED : 逆序补偿栈全部成功
    COMPENSATING --> COMPENSATION_FAILED : 任一补偿失败或超时 (保留未完成补偿栈现场供人工处理!)

    RUNNING --> COMPLETED : 到达 END 节点 -> 落盘终态 -> 清理 activeRuns 内存槽位

    COMPLETED --> [*]
    COMPENSATED --> [*]
    COMPENSATION_FAILED --> [*]
    FAILED --> [*]
    CANCELLED --> [*]
```

### 3.2 单节点执行微状态机（`WorkflowNodeState`）

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> EXECUTING : SuperstepScheduler 分配线程
    EXECUTING --> RETRY_WAIT : 可重试异常 且 attempt < maxAttempts
    RETRY_WAIT --> EXECUTING : 退避计时到期
    EXECUTING --> INTERRUPTED : 触发 interrupt(cursorIndex)
    INTERRUPTED --> EXECUTING : 注入对应游标 resumeValue 重入
    EXECUTING --> SUCCEEDED : 产出不可变 StatePatch (有补偿器则压入 Saga 栈)
    EXECUTING --> FAILED : 超时 / 不可重试异常 / 重试耗尽
    EXECUTING --> CANCELLED : CancellationScope 触发
```

### 3.3 双轨主动性仲裁状态机（`ProactivityArbiter`）

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> EVALUATING : Heartbeat 脉冲到达 / Cron 定时任务完成 / 异步事件到达

    EVALUATING --> SILENT_DROPPED : 输出为 HEARTBEAT_OK 或 无高价值变更 (零打扰, 不写可见对话)
    EVALUATING --> SUPPRESSED_DEFERRED : 当前 PAUSED / 免打扰时段(动态系统时区) / 活跃对话中 / 超出小时预算\n(写入延迟事件队列或记忆情景, 严禁打扰用户)
    EVALUATING --> DELIVERING : 通过全部门控且具备高价值信息

    DELIVERING --> DELIVERED_ACTIVE : 推送至当前活跃通道 (语音轻播报 / 文本卡片)
    DELIVERING --> DELIVERED_NOTIFICATION : 无活跃会话 -> 交由宿主系统通知渠道投递
    DELIVERED_ACTIVE --> IDLE : 记录 Activity View + 更新冷却计时
    DELIVERED_NOTIFICATION --> IDLE : 记录 Activity View + 更新冷却计时
    SILENT_DROPPED --> IDLE
    SUPPRESSED_DEFERRED --> IDLE
```

---

## 四、关键可靠性不变量

1. **并行分叉中断无损恢复**：在 `ParallelForkNode` 下，若分支 B 抛出 `WorkflowInterruptException`，引擎在取消其余在途分支前，在 `nodeStateLock` 内原子复制 `nodeStates` 快照，并持久化保存：已完成的兄弟分支 `succeededPatches`、已压栈补偿记录、以及 `pendingBranchIds`（含中断节点 B 及未完成分支）。`resume()` 时仅调度 `pendingBranchIds`，全部完成后连同已保存的 `succeededPatches` 一并交由 `JoinBarrierNode` 归约。
2. **按 `runId` 原子状态切换**：`resumeGraph(runId, cmd)` 在每实例互斥锁内完成状态校验与 `SUSPENDED_FOR_INPUT -> RUNNING` 原子落盘后，才提交至 `OrchestrationPool`，彻底免疫并发重入双跑。
3. **顺序多中断游标（`ResumeCursor`）**：每个节点维护按序索引的 `Map<Integer, Object> resumeValues` 与 `int callCursor`；节点内第 1、2、… 次调用 `ctx.interrupt(...)` 各自精确匹配对应恢复值，杜绝重入循环。
4. **严格类型保真编码**：`TypedJsonCheckpointCodec` 对数值写入显式类型标记（或严格区分 `i32`/`i64`/`f64`），确保 `Integer` 经落盘恢复后仍是 `Integer`。
5. **双路径 Saga 与现场保留**：`RUNNING` 失败或 `cancelGraph()` 均支持逆序执行补偿；每个补偿器受独立超时保护（默认 15s）；若出现部分失败，保留剩余未执行补偿栈于 `COMPENSATION_FAILED` 检查点中供审计与手动重试。
6. **完备取消与内存回收**：`WorkflowExecutionContext` 暴露的 `models()`、`tools()`、`subAgents()` 100% 绑定工作流 `CancellationScope`（`invokeModel` 取消底层流订阅、`invokeTool` 透传真实 `sessionId`/护栏/取消标记且异步支持 HITL 挂起而非同步死等）；Run 进入任一终态即刻从 `activeRuns` 移出，取消挂起工作流同步注销 `pendingApprovals`。
7. **暂停态绝对尊重**：`SessionPhase.PAUSED` 期间抑制一切主动语音与消息打扰（包括普通与高优先级任务），仅记入延迟队列待用户恢复后查看。

---

## 五、核心 Java 21 接口契约

```java
package com.yovo.biz_agent.model.workflow;

public enum WorkflowRunState {
    CREATED, RUNNING, SUSPENDED_FOR_INPUT,
    COMPENSATING, COMPENSATED, COMPENSATION_FAILED,
    COMPLETED, FAILED, CANCELLED
}

public record ParallelInterruptState(
    String forkNodeId,
    String joinNodeId,
    Map<String, Map<String, Object>> completedBranchPatches,
    Set<String> pendingBranchIds,
    Map<String, Integer> nodeInterruptCursors
) {}

public record HeartbeatSpec(
    String heartbeatId,
    long intervalMs,
    String checklistPrompt,
    boolean skipWhenBusy,
    boolean silentOnNoAction    // true -> 识别 "HEARTBEAT_OK" 静默丢弃
) {}

public record CronJobSpec(
    String jobId,
    String cronExpression,
    String graphOrAgentId,
    String payloadJson,
    boolean readOnlySandbox,    // 默认 true (无人值守强制只读)
    boolean deliverToUser
) {}
```
