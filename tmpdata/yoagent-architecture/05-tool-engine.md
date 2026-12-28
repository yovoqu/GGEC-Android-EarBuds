# 引擎 05：Tool Engine（工具注册、校验、读写调度与权限治理）

> **所属层**：L2 Agent SDK 能力与状态引擎层（`com.yovo.biz_agent.internal.kernel.tool`）  
> **对标标杆**：MCP `ToolAnnotations` 规范、Claude Code Tool Harness（读写分级并发 + Permission Rules）、OpenAI Agents SDK（Approval State + Structured Validation）、工业级 RPC 治理（Circuit Breaker / Rate Limiter / Artifact Spill）

---

## 一、现状源码审查与核心缺陷诊断

当前 Tool Engine 已有清晰的数据模型基础（`ToolCategory` 7 域、`ToolExecutionClass` 3 级、`ToolAnnotations` 4 注解、`ToolRiskTier` 3 级、`ToolOrigin` 4 来源、`DefaultToolRegistry`、`ToolDispatcher`），但在**生产级执行治理**上存在 **5 个核心薄弱项**：

| # | 源码位置 | 现状问题 | 严重性 |
|---|---|---|---|
| 1 | `ToolDispatcher.java` | **零 JSON Schema 参数前置校验**：LLM 传来的 `argumentsJson` 未经 Schema 校验就直接交给 `ToolExecutor` 执行；模型一旦传错字段类型、遗漏必填参数或拼错枚举值，工具直接抛异常，缺乏结构化的自纠正错误提示（`ValidationError`）。 | **P0** |
| 2 | `TurnExecutionLoop.java` | **盲目并行调度，存在状态竞态风险**：同轮模型返回多个 `ToolCall` 时，无论工具是否具有副作用全部并行执行——未按 `annotations.readOnlyHint()`（安全并发）vs `mutating / destructive`（强制严格串行保序）分离调度。 | **P0** |
| 3 | `ToolDispatcher.java` | **无工具级熔断器与限流器**：当某个外部工具、设备端点工具或网络 API 持续超时/失败时，没有 `CLOSED -> OPEN -> HALF_OPEN` 熔断器与令牌桶限流，模型会反复重试拖垮整条对话链路。 | **P0** |
| 4 | `ToolDispatcher.java` / `PendingApproval.java` | **HITL 审批机制不完整**：缺少审批超时自动拒绝机制（未签批超时必须默认安全拒签）；缺少策略记忆缓存（`ALLOW_ONCE` / `ALLOW_SESSION` / `DENY_ALWAYS`），导致用户每次同类操作都要重复弹窗；也不支持用户在审批时微调参数（Argument Edit）。 | **P1** |
| 5 | `ToolDispatcher.java` | **大结果暴力截断丢数据 + 无流式进度**：输出超过 12KB 直接字符串截断永久丢失尾部内容，未对接 `ArtifactSpillStore` 输出可分页重读的 `ArtifactRef`；耗时工具缺少进度事件回调给 UI。 | **P1** |

---

## 二、四维工具模型与风险治理矩阵（强化版）

保留并严格落实四维正交元数据，新增 **并发安全约束** 与 **来源可信度隔离**：

| 维度 | 枚举值 | 治理动作 |
|---|---|---|
| **D1 业务域 (`ToolCategory`)** | `DEVICE` / `MEMORY` / `KNOWLEDGE` / `PERCEPTION` / `ACTION` / `COMMUNICATION` / `SYSTEM` | 按 Agent `ToolPolicy` 域白名单过滤；硬件能力严格收敛于 `DEVICE`，且按 `endpointId` 作用域隔离 |
| **D2 执行模型 (`ToolExecutionClass`)** | `SYNC_FAST` (<3s) / `ASYNC_JOB` (长任务+进度) / `INTERACTIVE` (需人类交互) | `SYNC_FAST` 允许进实时语音快轨；`ASYNC_JOB` 自动派发后台任务并返回 `jobId`；`INTERACTIVE` 强制走确认挂起 |
| **D3 行为注解 (`ToolAnnotations`)** | `readOnly` / `destructive` / `idempotent` / `openWorld` | **`readOnly=true` 允许同轮并发；`readOnly=false` 强制串行队列**；仅 `idempotent=true` 允许自动指数退避重试 |
| **D4 风险与来源 (`ToolRiskTier` × `ToolOrigin`)** | `LOW` / `MEDIUM` / `HIGH` × `BUILTIN` / `PLUGIN` / `HOST_ENDPOINT` / `MCP_REMOTE` | **零信任原则**：来自 `MCP_REMOTE` 且标称 `openWorld=true` 或 `destructive=true` 的工具，**最低风险等级强制提升至 `MEDIUM` 或 `HIGH`**，绝不盲信远端自报低风险！ |

---

## 三、自底向上分层模块架构图

```mermaid
flowchart TB
    subgraph L4_PORT["对外契约 (ToolPort & GovernanceApi)"]
        TPort["ToolPort<br/>listVisibleTools(policy) / executeBatch(calls, ctx) / resolveApproval(ticketId, decision)"]
        GApi["GovernanceApi<br/>审批队列订阅 / 审批决策 / 会话权限规则管理 / 工具熔断状态查看"]
    end

    subgraph L3_SCHED["批次读写调度层 (Read-Write Batch Scheduler)"]
        BatchSched["ToolBatchScheduler<br/>拆分为 ReadOnly 并行组 (Semaphore 限并发) + Mutating 串行保序队列"]
        CancelBind["CancellationBinding<br/>绑定父 Run CancellationScope，超时/取消立即中断执行"]
    end

    subgraph L2_PIPELINE["单工具五段治理流水线 (ToolDispatcher Pipeline)"]
        S1["1. Visibility & Policy Gate<br/>AgentPolicy 校验 + Endpoint 作用域校验 + 命名空间防冲突"]
        S2["2. JsonSchemaValidator<br/>纯 Java Draft-7 子集校验 (type/required/enum/min/max/additionalProperties)<br/>失败返回结构化自纠正错误，零进入执行器"]
        S3["3. Health & Quota Guard<br/>Per-Tool CircuitBreaker (CLOSED/OPEN/HALF_OPEN) + RateLimiter"]
        S4["4. HitlApprovalEngine<br/>风险分级 + 规则缓存 (ALLOW_ONCE/ALLOW_SESSION/DENY_ALWAYS)<br/>加密 Ticket + 超时自动安全拒签 + 参数编辑支持"]
        S5["5. Execution, Retry & Output Guard<br/>幂等指数退避重试 + 进度回调 + Output Guardrail + SecretRedactor + ArtifactSpill"]
    end

    subgraph L1_REG["多源工具注册中心 (ToolRegistry)"]
        Reg["ToolRegistryImpl (命名空间隔离: builtin.* / endpoint.<id>.* / mcp.<server>.*)<br/>动态注册/注销广播 -> 联动 Skill Engine 重新评估依赖"]
    end

    subgraph L0_SPI["统一多源工具接入器 (Tool Providers / Connectors — 全部经 Tool Engine 统一治理)"]
        Exec_Built["内置工具源 (Memory / Skill / Artifact)"]
        Exec_Host["宿主端点工具源 (通过 :app 网关注册，内核零设备耦合)"]
        Exec_Mcp["MCP Adapter 接入器 (06 MCP Adapter 作为 Tool Engine 的外部协议 Provider，零独立工具体系)"]
    end

    TPort --> BatchSched
    GApi --> S4
    BatchSched --> S1
    BatchSched --> CancelBind
    S1 --> S2 --> S3 --> S4 --> S5
    S1 --> Reg
    S5 --> Exec_Built
    S5 --> Exec_Host
    S5 --> Exec_Mcp
```

---

## 四、核心状态机设计

### 4.1 单次工具调用全生命周期 FSM（`ToolInvocationState`）

```mermaid
stateDiagram-v2
    [*] --> RECEIVED : ToolBatchScheduler 派发调用 (callId, name, rawArgs)

    RECEIVED --> POLICY_DENIED : 工具未注册 / Agent Policy 禁止 / 端点作用域越权
    RECEIVED --> VALIDATING : 权限可见性通过

    VALIDATING --> SCHEMA_ERROR : JSON 语法错误或 Schema 校验失败 (返回字段级自纠正提示)
    VALIDATING --> CIRCUIT_CHECK : Schema 校验通过

    CIRCUIT_CHECK --> FAST_FAILED : 熔断器 OPEN 或触发 RateLimit 限流
    CIRCUIT_CHECK --> HITL_EVAL : 健康度与配额放行

    HITL_EVAL --> AWAITING_HUMAN : 风险 >= 策略阈值且无 ALLOW_SESSION 缓存 -> 生成 Ticket 挂起
    HITL_EVAL --> EXECUTING : 低风险或命中 ALLOW_SESSION 规则

    AWAITING_HUMAN --> EXECUTING : 人类批准 (ALLOW_ONCE / ALLOW_SESSION，可带修订参数)
    AWAITING_HUMAN --> HUMAN_REJECTED : 人类拒绝 / DENY_ALWAYS / 等待超时 (默认安全拒签)
    AWAITING_HUMAN --> CANCELLED : 父 Run 取消

    EXECUTING --> RETRY_BACKOFF : 失败且可重试 (idempotent=true && retryCount < maxRetries)
    RETRY_BACKOFF --> EXECUTING : 退避计时到期重试
    RETRY_BACKOFF --> EXEC_FAILED : 父 Run 取消或熔断打开

    EXECUTING --> POST_PROCESSING : ToolExecutor 返回结果 (记录熔断成功)
    EXECUTING --> EXEC_FAILED : 不可重试异常 / 超时 (记录熔断失败)
    EXECUTING --> CANCELLED : 父 Run 取消

    POST_PROCESSING --> SPILLED_SUCCESS : 输出 > 8KB -> 落盘 ArtifactSpillStore，返回 ArtifactRef + 预览
    POST_PROCESSING --> SUCCEEDED : 输出 <= 8KB -> SecretRedactor 脱敏 + OutputGuardrail 通过

    POLICY_DENIED --> [*]
    SCHEMA_ERROR --> [*]
    FAST_FAILED --> [*]
    HUMAN_REJECTED --> [*]
    EXEC_FAILED --> [*]
    CANCELLED --> [*]
    SPILLED_SUCCESS --> [*]
    SUCCEEDED --> [*]
```

### 4.2 工具级熔断器 FSM（`ToolCircuitState`）

```mermaid
stateDiagram-v2
    [*] --> CLOSED : 正常放行 (滑动窗口统计失败率)
    CLOSED --> OPEN : 60s 内连续失败 >= 3 次或失败率 >= 60%
    OPEN --> HALF_OPEN : 冷却时间到期 (默认 30s)
    HALF_OPEN --> CLOSED : 探测调用成功
    HALF_OPEN --> OPEN : 探测调用再次失败 (冷却时间翻倍，上限 5min)
```

---

## 五、严格包封装与接口契约（Java 21）

```java
// com.yovo.biz_agent.model.tool
public enum ApprovalDecisionKind {
    ALLOW_ONCE,
    ALLOW_SESSION,
    DENY_ONCE,
    DENY_ALWAYS,
    TIMED_OUT
}

public record ApprovalResolution(
    String ticketId,
    ApprovalDecisionKind decision,
    @Nullable String editedArgumentsJson, // 允许用户在审批时修改参数
    @Nullable String reason
) {}

public record ToolSchemaValidationError(
    String path,       // e.g. "$.limit"
    String expected,   // e.g. "integer in [1..100]"
    String actual,     // e.g. "string(\"ten\")"
    String message
) {}

public sealed interface ToolBatchDispatchResult {
    record Completed(List<ToolCallOutput> outputs) implements ToolBatchDispatchResult {}
    record SuspendedForApproval(List<PendingApproval> tickets, List<ToolCallOutput> alreadyDone)
        implements ToolBatchDispatchResult {}
}
```

### 关键不变式
1. **读并发、写保序**：假设一轮返回 `[readA, readB, writeC, readD, writeE]`，`ToolBatchScheduler` 按**屏障分段**：`{readA, readB}` 并发 → `writeC` 串行 → `readD` 执行 → `writeE` 串行，**绝不允许 `readD` 抢跑在 `writeC` 之前**（保持因果序！）。
2. **命名空间冲突免疫**：当 MCP Server 或多硬件端点同时注册同名工具（如两个设备都有 `take_photo`），注册中心自动施加规范化前缀（`mcp__<server>__<tool>` / `ep__<endpoint>__<tool>`）并保持反查映射表。
3. **默认安全拒签**：`AWAITING_HUMAN` 计时器到期（默认 60s，可按工具配置）自动转为 `TIMED_OUT -> HUMAN_REJECTED`，绝不默认放行高危动作。

---

## 六、分阶段重构清单

- **P0**：
  1. 在 `internal/kernel/tool/` 中实现零外部重型依赖的纯 Java `JsonSchemaValidator`（支持 Draft-7 核心子集：`type`, `required`, `properties`, `enum`, `minimum/maximum`, `minLength/maxLength`, `items`, `additionalProperties`）。
  2. 实现因果保序的 `ToolBatchScheduler`（连续 `readOnly` 并发组 + `mutating` 串行屏障）。
  3. 为 `ToolDispatcher` 接入 `ToolCircuitBreaker`、`ToolRateLimiter` 与 `ArtifactSpillPort`（替换当前 12KB 暴力硬截断）。
- **P1**：
  1. 升级 `HitlApprovalEngine`：支持超时自动安全拒签、会话策略规则缓存（`ALLOW_SESSION` / `DENY_ALWAYS`）与参数修订回传。
  2. 支持 `ASYNC_JOB` 工具流式进度事件透传至 `AgentEventBus`。
- **P2**：
  1. 支持工具执行耗时/成功率/熔断状态实时诊断导出与策略可视化配置。
