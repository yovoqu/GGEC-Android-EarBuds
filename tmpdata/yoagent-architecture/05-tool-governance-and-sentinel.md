# 05 工具治理与 Sentinel 安全引擎（Tool Governance & Sentinel）

> **所属层**：L1 YoAgent Harness（`com.yovo.biz_agent.internal.kernel.tool`）  
> **设计原则**：全通道唯一 `ToolPort` · 确定性 Sentinel 门禁 · 后台默认只读 · 因果读写屏障 · 凭证隔离

---

## 一、模块定位与职责边界

工具治理与 Sentinel 引擎是全平台**唯一**的工具注册、校验、调度、权限裁决、护栏与审计出口。无论是 Text、Realtime Voice、Workflow、Sub-Agent 还是 Background 任务，所有工具来源（内置、插件、热插拔 Device Node、MCP 远端服务）100% 统一经由 `ToolPort` 治理，绝不设旁路。

---

## 二、四维正交工具模型与零信任风险矩阵

| 维度 | 枚举取值 | 治理动作 |
|---|---|---|
| **D1 业务域 (`ToolCategory`)** | `MEDIA_PERCEPTION` / `ENDPOINT_TELEMETRY` / `ENDPOINT_CONTROL` / `PERSONAL_DATA` / `EXTERNAL_SERVICE` / `AGENT_ORCHESTRATION` / `SYSTEM` | 按 Agent `ToolPolicy` 域白名单过滤；硬件能力按 `endpointId` 隔离 |
| **D2 执行模型 (`ToolExecutionClass`)** | `REFLEX_INLINE` (<500ms) / `INTERACTIVE_TURN` (<15s) / `ASYNC_BACKGROUND` (长任务) | `REFLEX_INLINE` 可同步走实时快轨；`ASYNC_BACKGROUND` 自动派发后台并返回 `jobId` |
| **D3 行为注解 (`ToolAnnotations`)** | `readOnly` / `destructive` / `idempotent` / `openWorld` | **`readOnly=true` 连续组并行；`readOnly=false` 强制串行屏障**；仅 `idempotent=true` 允许退避重试；后台无人值守默认仅放行 `readOnly=true` |
| **D4 风险与来源 (`ToolRiskTier` × `ToolOrigin`)** | `TIER_0_READ_ONLY` / `TIER_1_STATE_MUTATING` / `TIER_2_CONSEQUENTIAL_HITL` × `BUILTIN_CORE` / `AGENT_PRIVATE` / `HOST_ENDPOINT` / `EXTERNAL_MCP` | **零信任原则**：来源由 `ToolPort.registerSourceTools(ownerId, origin, ...)` 强制锁定，扩展不可伪造 `BUILTIN_CORE`；`EXTERNAL_MCP` 伴随 `openWorld=true` 或 `destructive=true` 时最低风险自动提升至 `TIER_1` / `TIER_2` |

---

## 三、总体分层架构图

```mermaid
flowchart TB
    subgraph L4_PORT["对外唯一入口 (ToolPort & GovernanceApi)"]
        TPort["ToolPort\nregisterSourceTools(ownerId, origin, tools) / detachSourceTools(ownerId)\nlistVisibleTools(ctx) / executeBatch(calls, ctx) / resolveApproval(res)\ncancelPendingForSession(sessionId) / cancelPendingForRun(runId)"]
        GApi["GovernanceApi\npendingApprovals / resolveApproval / permissionRules / healthSnapshots"]
    end

    subgraph L3_SCHED["因果读写屏障调度层"]
        Sched["ToolBatchScheduler\n连续 readOnly 并发段 + mutating 串行屏障\n挂起时完整保存 collectedOutputs + pendingTickets + remainingCalls"]
        Cancel["CancellationBinding\n绑定 Run CancellationScope + 幂等键 hash(threadId+step+callId)"]
    end

    subgraph L2_PIPE["单工具六段确定性治理流水线"]
        S1["1. Visibility & Zero-Trust Policy Gate\n策略过滤 + 命名空间幂等前缀解析 + 风险下限提权"]
        S2["2. StrictJsonSchemaValidator\nRFC 8259 严格解析 / 预编译正则+ReDoS 防护\n支持 type/required/enum/const/oneOf/anyOf/allOf/min/max/items"]
        S3["3. Health & Quota Guard\nPer-Tool CircuitBreaker (CLOSED/OPEN/HALF_OPEN) + TokenBucket RateLimiter"]
        S4["4. Sentinel Permission & HitlPolicyEngine\n确定性评估链: Hooks -> Deny -> Ask -> Mode -> Allow\n后台默认 Read-Only / 会话规则缓存 / 超时双向唤醒安全拒签 / 修订参数重校验"]
        S5["5. Execution & Idempotent Retry\n强制超时 + 幂等退避重试 + 线程池关闭异常安全防护 + Surrogate 凭据注入"]
        S6["6. GuardrailChain + SecretRedactor + ArtifactSpill\n三阶段护栏 (Fail-Closed 策略) + 全格式密钥脱敏 + >8KB 产物卸载\n同步重塑 outcome 与 outputJson 保持严格一致"]
    end

    subgraph L1_SOURCES["全平台统一工具源 (零旁路注册)"]
        SrcCore["builtin.memory / builtin.skill / builtin.artifact"]
        SrcAgent["agent.yobot 私有工具 (stay_silent / escalate_to_reasoner / subagent_*)"]
        SrcNode["HOST_ENDPOINT: 热插拔 Device Node 工具 (ep__<nodeId>__<name>)"]
        SrcMcp["EXTERNAL_MCP: MCP Tool Bridge (mcp__<serverId>__<name>)"]
    end

    TPort --> Sched --> S1
    GApi --> S4
    Sched --> Cancel
    S1 --> S2 --> S3 --> S4 --> S5 --> S6
    SrcCore & SrcAgent & SrcNode & SrcMcp --> TPort
```

---

## 四、核心状态机设计

### 4.1 单次工具调用全生命周期 FSM（`ToolInvocationState`）

```mermaid
stateDiagram-v2
    [*] --> RECEIVED : ToolBatchScheduler 派发 (callId, name, rawArgs, idempotencyKey)

    RECEIVED --> POLICY_DENIED : 未注册 / ToolPolicy 禁止 / 后台模式拦截写操作 / 作用域越权
    RECEIVED --> VALIDATING : 策略与来源校验通过

    VALIDATING --> SCHEMA_ERROR : 非标准 JSON 或 Schema 校验失败 (返回字段级自纠正提示)
    VALIDATING --> HEALTH_CHECK : Schema 校验通过

    HEALTH_CHECK --> FAST_FAILED : 熔断器 OPEN 或触发 RateLimiter
    HEALTH_CHECK --> SENTINEL_EVAL : 健康度与配额通过

    SENTINEL_EVAL --> POLICY_DENIED : 命中 Deny Hook / DENY_ALWAYS 规则
    SENTINEL_EVAL --> AWAITING_HUMAN : 命中 Ask Hook / 风险 >= 策略阈值且无 ALLOW_SESSION
    SENTINEL_EVAL --> EXECUTING : 命中 Allow 且未触发确认 (低风险或 ALLOW_SESSION)

    AWAITING_HUMAN --> VALIDATING : 批准且用户修订了参数 (强制重新走 Schema 校验!)
    AWAITING_HUMAN --> EXECUTING : 批准 (ALLOW_ONCE / ALLOW_SESSION)
    AWAITING_HUMAN --> HUMAN_REJECTED : 拒绝 / DENY_ALWAYS / 60s 超时 (双向回调唤醒上层 Run/Workflow)
    AWAITING_HUMAN --> CANCELLED : 父 Run 或会话取消 (立即注销票据)

    EXECUTING --> RETRY_BACKOFF : 可重试失败且 idempotent=true 且未超重试上限
    RETRY_BACKOFF --> EXECUTING : 退避计时到期 (携带同一 idempotencyKey)
    RETRY_BACKOFF --> EXEC_FAILED : 取消 / 熔断打开 / 线程池关闭

    EXECUTING --> POST_PROCESSING : 返回 ToolOutcome (记录熔断成功)
    EXECUTING --> EXEC_FAILED : 不可重试异常 / 执行超时 (记录熔断失败)
    EXECUTING --> CANCELLED : 父取消信号

    POST_PROCESSING --> SPILLED_SUCCEEDED : 载荷 > 8KB -> 落盘 ArtifactSpillStore (同步更新 outcome)
    POST_PROCESSING --> SUCCEEDED : GuardrailChain(OUTPUT) + SecretRedactor 完成

    POLICY_DENIED --> [*]
    SCHEMA_ERROR --> [*]
    FAST_FAILED --> [*]
    HUMAN_REJECTED --> [*]
    EXEC_FAILED --> [*]
    CANCELLED --> [*]
    SPILLED_SUCCEEDED --> [*]
    SUCCEEDED --> [*]
```

### 4.2 Sentinel HITL 审批票据状态机

```mermaid
stateDiagram-v2
    [*] --> PENDING : 生成唯一 ticketId + 启动 60s 超时定时器 + 发布 TopicId.TOOL

    PENDING --> APPROVED_ONCE : 用户点击允许本次 (支持手机弹窗或穿戴物理键确认)
    PENDING --> APPROVED_SESSION : 用户选择本会话允许同类操作 (写入会话规则缓存)
    PENDING --> REJECTED_ONCE : 用户拒绝本次
    PENDING --> REJECTED_ALWAYS : 用户选择永久禁止 (写入持久化规则表)
    PENDING --> TIMED_OUT : 60s 超时未签批 (安全默认拒绝 + 回调唤醒等待方!)
    PENDING --> REVOKED : 关联 Run / Session / Workflow 取消 (原子清理无残留)

    APPROVED_ONCE --> [*]
    APPROVED_SESSION --> [*]
    REJECTED_ONCE --> [*]
    REJECTED_ALWAYS --> [*]
    TIMED_OUT --> [*]
    REVOKED --> [*]
```

### 4.3 工具级熔断器 FSM（`ToolCircuitState`）

```mermaid
stateDiagram-v2
    [*] --> CLOSED : 正常放行 (60s 滑动窗口统计)
    CLOSED --> OPEN : 连续失败 >= 3 次或失败率 >= 60%
    OPEN --> HALF_OPEN : 冷却期到期 (初始 30s)
    HALF_OPEN --> CLOSED : 探测调用成功
    HALF_OPEN --> OPEN : 探测调用失败 (退避翻倍，上限 5min)
```

---

## 五、关键安全与一致性不变量

1. **命名空间幂等前缀（`ToolNamespaceResolver`）**：按 `ToolOrigin` 确定规范前缀——`EXTERNAL_MCP` 为 `mcp__<sanitizedServerId>__`、`HOST_ENDPOINT` 为 `ep__<sanitizedEndpointId>__`；输入工具名若已包含相同规范前缀则直接复用，绝不叠加双重前缀。
2. **审批超时与取消双向闭环**：无论是单工具还是批次模式，`HitlPolicyEngine` 在票据进入 `TIMED_OUT` 或 `REVOKED` 时**必回调**绑定该票据的上层通知处理器（`RunCoordinator` / `SubAgentRunner` / `SuperstepWorkflowEngine`），彻底杜绝调用方无限挂起。
3. **修订参数必重校验**：用户在 HITL 弹窗中编辑 `editedArgumentsJson` 后，必须重新经过 `StrictJsonSchemaValidator` 与 `GuardrailChain(TOOL)` 才允许执行。
4. **统一 `GuardrailChain`（Fail-Closed）与 `SecretRedactor`**：
   - 全通道在 `INPUT` 阶段传递真实的 `(globalEnabled, networkAvailable)`，并将 `Allow.sanitizedText()` 回流写入模型请求；
   - 对未注册的 `guardrailId` 采用 **Fail-Closed**（拒放并记录告警）；
   - 单一权威 `SecretRedactor` 完整覆盖 OpenAI (`sk-...` 含 `_`)、Anthropic (`sk-ant-...` 含 `_`)、Google Gemini (`AIza...`) 及标准 JSON 键值对 (`"api_key"\s*:\s*"..."`)。
5. **Surrogate 凭据隔离**：LLM 与工具入参永不包含明文 API Key / OAuth Token；外部调用在出口网关层通过占位符句柄替换为真实凭据。
6. **变更广播驱动技能重评**：`ToolPort.registerSourceTools / detachSourceTools` 执行完毕后统一触发目录变更监听，实时驱动 `SkillEngineImpl` 重评技能可用性与实时会话工具同步。

---

## 六、核心 Java 21 接口契约

```java
package com.yovo.biz_agent.model.tool;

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
    @Nullable String editedArgumentsJson,
    @Nullable String reason
) {}

public enum ToolPermissionStage {
    HOOKS, DENY_RULE, ASK_RULE, PERMISSION_MODE, ALLOW_RULE
}

public sealed interface ToolBatchDispatchResult {
    record Completed(List<ToolCallOutput> outputs) implements ToolBatchDispatchResult {}
    record SuspendedForApproval(
        List<PendingApproval> pendingTickets,
        List<ToolCallOutput> collectedOutputs,
        List<ToolCallRequest> remainingCalls
    ) implements ToolBatchDispatchResult {}
}
```
