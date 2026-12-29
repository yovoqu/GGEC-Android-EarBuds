# 05 工具治理、Sentinel 与一等策略引擎（Tool Governance, Sentinel & Policy Engine）

> **所属层**：L1 YoAgent Harness（`com.yovo.biz_agent.internal.kernel.tool` + `com.yovo.biz_agent.internal.kernel.policy` + `com.yovo.biz_agent.internal.kernel.security`）  
> **设计原则**：全通道唯一 `ToolPort` · 一等 `PolicyPort` 策略引擎（7 阶段统一治理）· 单一实时 `RuntimeFlags` · 确定性 Sentinel 门禁 · 后台默认只读 · 因果读写屏障 · 凭证隔离与可追溯审计

---

## 一、模块定位与职责边界

本层由两大紧密协同但职责正交的引擎组成：

1. **工具治理引擎（`ToolPort` / `ToolEngineImpl`）**：全平台**唯一**的工具注册、Schema 校验、因果读写屏障调度、熔断限流与幂等重试出口。无论是 Text、Realtime Voice、Workflow、Sub-Agent 还是 Background 任务，所有工具来源（内置、插件、热插拔 Device Node、MCP 远端服务）100% 统一经由 `ToolPort` 治理，绝不设旁路。
2. **一等策略治理引擎（`PolicyPort` / `DefaultPolicyEngine`）**：全平台**唯一**的横切策略与安全裁决引擎，跨越 **7 个 `PolicyPhase`**（`INPUT` / `TOOL_INPUT` / `TOOL_OUTPUT` / `MODEL_OUTPUT` / `MODEL_ROUTE` / `WORKFLOW_NODE` / `MCP_REVERSE_REQUEST`），通过单一实时 **`RuntimeFlags`**（`globalEnabled` + `networkAvailable`）统一收敛全局开关、离线阻断、护栏链（`GuardrailChain`）、零信任有效风险底线、Sentinel HITL 权限策略、全格式敏感凭据脱敏（`SecretRedactor`）与有界结构化审计（`PolicyAuditStore` → `GovernanceApi.recentPolicyAudits()`）。

---

## 二、四维正交工具模型与零信任风险矩阵

| 维度 | 枚举取值 | 治理动作 |
|---|---|---|
| **D1 业务域 (`ToolCategory`)** | `MEDIA_PERCEPTION` / `ENDPOINT_TELEMETRY` / `ENDPOINT_CONTROL` / `PERSONAL_DATA` / `EXTERNAL_SERVICE` / `AGENT_ORCHESTRATION` / `SYSTEM` | 按 Agent `ToolPolicy` 域白名单过滤；硬件能力按 `endpointId` 隔离 |
| **D2 执行模型 (`ToolExecutionClass`)** | `REFLEX_INLINE` (<500ms) / `INTERACTIVE_TURN` (<15s) / `ASYNC_BACKGROUND` (长任务) | `REFLEX_INLINE` 可同步走实时快轨；`ASYNC_BACKGROUND` 自动派发后台并返回 `jobId` |
| **D3 行为注解 (`ToolAnnotations`)** | `readOnly` / `destructive` / `idempotent` / `openWorld` | **`readOnly=true` 连续组并行；`readOnly=false` 强制串行屏障**；仅 `idempotent=true` 允许退避重试；后台无人值守默认仅放行 `readOnly=true` |
| **D4 风险与来源 (`ToolRiskTier` × `ToolOrigin`)** | `TIER_0_READ_ONLY` / `TIER_1_STATE_MUTATING` / `TIER_2_CONSEQUENTIAL_HITL` × `BUILTIN_CORE` / `AGENT_PRIVATE` / `HOST_ENDPOINT` / `EXTERNAL_MCP` | **零信任原则**：来源由 `ToolPort.registerSourceTools(ownerId, origin, ...)` 强制锁定，扩展不可伪造 `BUILTIN_CORE`；`EXTERNAL_MCP` 伴随 `openWorld=true` 或 `destructive=true` 时最低风险自动提升至 `TIER_1` / `TIER_2` |

---

## 三、一等策略治理引擎架构（`PolicyPort` & `DefaultPolicyEngine`）

### 3.1 七阶段策略覆盖矩阵（`PolicyPhase`）

| `PolicyPhase` | 触发点与调用引擎 | 治理动作 |
|---|---|---|
| **`INPUT`** | `ReasoningLoop` / `RealtimeRunner` 接收用户输入 | 校验单一 `RuntimeFlags`（全局关闭/离线阻断）→ 执行 `GuardrailChain(INPUT)` → 回流 `sanitizedPayload` → 记录审计 |
| **`TOOL_INPUT`** | `ToolEngineImpl` 工具派发前与 HITL 参数修订后 | 校验 `RuntimeFlags` → 显式禁止表与 `maxRiskTier` 零信任有效风险底线校验 → `GuardrailChain(TOOL_INPUT)` → `HitlPolicyEngine` 裁决（批准/挂起/拒绝） |
| **`TOOL_OUTPUT`** | `ToolEngineImpl` 工具执行完成后 | 校验 `RuntimeFlags` → `SecretRedactor` 自动脱敏 → `GuardrailChain(TOOL_OUTPUT)` → 同步重塑 `outcome` 与 `outputJson` |
| **`MODEL_OUTPUT`** | `ReasoningLoop` 终态收尾前 | 校验 `RuntimeFlags` → `SecretRedactor` 自动脱敏 → `GuardrailChain(OUTPUT)` → 阻断或回流安全文本 |
| **`MODEL_ROUTE`** | `ModelRoutingPort` 路由与端点选择边界 | 记录路由策略拒签/降级审计与离线阻断门禁 |
| **`WORKFLOW_NODE`** | `SuperstepWorkflowEngine` 节点准入与中断门禁 | 工作流节点级安全开关与人工审批/审计统一归口 |
| **`MCP_REVERSE_REQUEST`** | `McpSamplingBridge` / `McpElicitationBridge` | 拦截与审计 MCP 远端 Server 发起的反向 Sampling / Elicitation 请求 |

### 3.2 工具治理与策略引擎分层架构图

```mermaid
flowchart TB
    subgraph L4_PORT["对外控制面与引擎端口 (ToolPort / PolicyPort / GovernanceApi)"]
        TPort["ToolPort\nregisterSourceTools(ownerId, origin, tools) / detachSourceTools(ownerId)\nlistVisibleTools(ctx) / executeBatch(calls, ctx) / resolveApproval(res)\ncancelPendingForSession(sessionId) / cancelPendingForRun(runId)"]
        PPort["PolicyPort (DefaultPolicyEngine)\nevaluateInput / evaluateToolCall / evaluateToolArguments\nevaluateToolOutput / evaluateModelOutput / redactText / recordAudit"]
        GApi["GovernanceApi\nsetGlobalEnabled / setNetworkAvailable / recentTraces / recentPolicyAudits()"]
    end

    subgraph L3_POLICY["一等策略引擎内核 (:biz_agent/internal/kernel/policy + security)"]
        Flags["单一实时 RuntimeFlags 源\n(globalEnabledSupplier + networkAvailableSupplier — 全通道零旁路)"]
        GChain["GuardrailChain (Fail-Closed)\nINPUT / TOOL_INPUT / TOOL_OUTPUT / OUTPUT"]
        Hitl["HitlPolicyEngine (Sentinel 评估链)\nHooks -> Deny -> Ask -> Mode -> Allow / 后台默认 Read-Only"]
        Redactor["SecretRedactor (扩展凭据脱敏)\nPEM / Anthropic / OpenAI / Google / AWS / GitHub / Bearer / JWT / JSON api_key"]
        Audit["PolicyAuditStore (512 条有界线程安全环形缓存)\n+ AgentEventBus(TopicId.SYSTEM) 结构化事件广播"]
    end

    subgraph L2_SCHED["工具调度与执行流水线 (:biz_agent/internal/kernel/tool)"]
        Sched["ToolBatchScheduler\n连续 readOnly 并发段 + mutating 串行屏障\n挂起时完整保存 collectedOutputs + pendingTickets + remainingCalls"]
        S2["StrictJsonSchemaValidator\nRFC 8259 严格解析 / 预编译正则 + ReDoS 防护"]
        S3["Per-Tool CircuitBreaker (CLOSED/OPEN/HALF_OPEN) + TokenBucket RateLimiter"]
        S5["Execution & Idempotent Retry + ArtifactSpillStore (>8KB 自动卸载)"]
    end

    subgraph L1_SOURCES["全平台统一工具源 (零旁路注册)"]
        SrcCore["builtin.memory / builtin.skill / builtin.artifact"]
        SrcAgent["agent.yobot 私有工具 (stay_silent / escalate_to_reasoner / subagent_*)"]
        SrcNode["HOST_ENDPOINT: 热插拔 Device Node 工具 (ep__{nodeId}__{name})"]
        SrcMcp["EXTERNAL_MCP: MCP Tool Bridge (mcp__{serverId}__{name})"]
    end

    GApi --> Flags
    GApi --> Audit
    TPort --> Sched --> S2 --> S3 --> PPort --> S5 --> PPort
    PPort --> Flags
    PPort --> GChain
    PPort --> Hitl
    PPort --> Redactor
    PPort --> Audit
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
2. **单一实时 `RuntimeFlags` 零旁路门禁**：全局开关（`globalEnabled`）与网络可达性（`networkAvailable`）由单一实时 `Supplier` 注入 `DefaultPolicyEngine` 与 `ReasoningLoop`/`SubAgentRunner`，在 `INPUT`、`TOOL_INPUT`、`TOOL_OUTPUT`、`MODEL_OUTPUT` 全阶段一致生效，消除子代理或工具层面的标志分叉。
3. **审批超时与取消双向闭环**：无论是单工具还是批次模式，`HitlPolicyEngine` 在票据进入 `TIMED_OUT` 或 `REVOKED` 时**必回调**绑定该票据的上层通知处理器（`RunCoordinator` / `SubAgentRunner` / `SuperstepWorkflowEngine`），彻底杜绝调用方无限挂起。
4. **修订参数必重校验**：用户在 HITL 弹窗中编辑 `editedArgumentsJson` 后，必须重新经过 `StrictJsonSchemaValidator` 与 `PolicyPort.evaluateToolArguments(...)`（重走 `RuntimeFlags` 与 `TOOL_INPUT` 护栏，不重复挂起 HITL）才允许执行。
5. **Fail-Closed `GuardrailChain` 与扩展 `SecretRedactor`**：
   - 未注册的 `guardrailId` 采用 **Fail-Closed**（拒放并记录策略审计）；
   - 单一权威 `SecretRedactor` 完整覆盖 **PEM 私钥**（`-----BEGIN ... PRIVATE KEY-----`）、**Anthropic**（`sk-ant-...`）、**OpenAI**（`sk-` / `sk-proj-` / `sk-live-` / `sk-svcacct-`）、**Google**（`AIza...`）、**AWS Access Key**（`AKIA...`）、**GitHub Token**（`ghp_/gho_/ghu_/ghs_/ghr_`）、**Bearer Token**、**JWT**（`eyJ...`）以及 **JSON / 通用 `api_key` 键值对**；前缀负向后行断言不含 `_` 以拦截下划线内嵌密钥，并对匹配长度施加上限（256 字符）防止误吞超长载荷。
6. **全链路结构化策略审计（`PolicyAuditStore`）**：所有 `DENY`、`REQUIRE_APPROVAL`、`REDACT` 裁决及审批结果均经 `SecretRedactor` 清洗后写入 `PolicyAuditStore`（有界线程安全环形缓冲区，默认容量 512）并同步发布至 `AgentEventBus(TopicId.SYSTEM)`，宿主与 UI 通过 `GovernanceApi.recentPolicyAudits()` 实时审查。
7. **Surrogate 凭据隔离**：LLM 与工具入参永不包含明文 API Key / OAuth Token；外部调用在出口网关层通过占位符句柄替换为真实凭据。
8. **变更广播驱动技能重评**：`ToolPort.registerSourceTools / detachSourceTools` 执行完毕后统一触发目录变更监听，实时驱动 `SkillEngineImpl` 重评技能可用性与实时会话工具同步。

---

## 六、核心 Java 21 接口契约

```java
package com.yovo.biz_agent.model.policy;

public enum PolicyPhase {
    INPUT, TOOL_INPUT, TOOL_OUTPUT, MODEL_OUTPUT,
    MODEL_ROUTE, WORKFLOW_NODE, MCP_REVERSE_REQUEST
}

public sealed interface PolicyVerdict {
    record Allow(@Nullable String sanitizedPayload) implements PolicyVerdict {
        public static final Allow PASS = new Allow(null);
    }
    record RequireApproval(ToolRiskTier effectiveRiskTier, String reason) implements PolicyVerdict {}
    record Deny(String ruleId, String reason) implements PolicyVerdict {}
}

public record PolicyAuditRecord(
    String auditId,
    @Nullable String traceId,
    @Nullable String runId,
    @Nullable String sessionId,
    String agentId,
    PolicyPhase phase,
    String subject,
    String verdictKind,
    @Nullable String ruleId,
    @Nullable ToolRiskTier riskTier,
    @Nullable String detail,
    long timestampMs
) {}
```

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
