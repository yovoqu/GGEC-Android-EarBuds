# 模块 01：Agent 基座运行时内核与治理层架构设计

> **包路径**：`com.yovo.biz_agent`（门面）、`com.yovo.biz_agent.api`、`com.yovo.biz_agent.spi`、`com.yovo.biz_agent.internal.kernel.runtime`、`com.yovo.biz_agent.internal.kernel.model`、`com.yovo.biz_agent.internal.kernel.security`、`com.yovo.biz_agent.internal.kernel.telemetry`

---

## 一、职责边界与非目标

| 维度 | 负责（OWN） | 严禁（NON-GOALS） |
|---|---|---|
| **运行时装配** | `YoAgentPlatform` 统一装配所有内核引擎并按 ISP 暴露 9 个窄接口句柄 | 严禁知道具体插件名称（`YoBot`/`Chat`）、严禁在基座中硬编码默认品牌名 |
| **并发模型** | 单线程 Actor 串行泳道保证所有状态机/快照原子演进；IO / Timer / Callback 严格隔离 | 严禁在 Actor 线程执行阻塞网络/磁盘/音频解码操作 |
| **模型路由** | 按 `ModelRole`（`PRIMARY` / `REASONER` / `UTILITY`）与能力需求自动路由 + 熔断降级 | 严禁按模型 ID 前缀字符串猜测能力（权威真源由 L0 `ProviderCatalogApi` 提供） |
| **安全与观测** | 三阶段 Guardrail 链、敏感凭据脱敏（`SecretRedactor`）、OpenTelemetry 风格 Span 追踪、事件总线 | 严禁在日志/快照/错误详情中泄露 API Key 或原始凭证 |

---

## 二、模块架构与并发泳道图

```mermaid
flowchart TB
    subgraph Facade["公开门面 (YoAgentPlatform — ISP 9 窄句柄)"]
        API_RT["RealtimeChannelApi"]
        API_CV["ConversationApi"]
        API_WF["WorkflowApi"]
        API_MR["ModelRoutingApi"]
        API_CT["ProviderCatalogApi"]
        API_EX["ExtensionApi"]
        API_GV["GovernanceApi"]
        API_MM["MemoryApi"]
        API_WK["WakeupApi"]
    end

    subgraph Lanes["四线程严格隔离并发模型"]
        L_Actor["Actor 串行泳道 (yo-agent-actor, 1 thread)<br/>唯一写所有 FSM / Snapshot / SessionRecord / BeliefState"]
        L_IO["IO 并发池 (yo-agent-io, 2-4 threads)<br/>工具执行 / Workflow / System 2 / 磁盘落盘"]
        L_Timer["调度定时池 (yo-agent-timer, 1 thread)<br/>看门狗 / 重连退避 / 工具超时 / Heartbeat"]
        L_CB["宿主回调线程 (Main / Custom Executor)<br/>只读 Snapshot 与事件分发，绝不阻塞内核"]
    end

    subgraph Core["AgentRuntimeCore (基座中枢)"]
        RegA["DefaultAgentRegistry<br/>(按 ID 与 Capability 检索插件)"]
        Arb["ChannelArbiter<br/>(通道仲裁与抢占策略)"]
        Router["ModelRouter + EndpointCircuitBreaker<br/>(PRIMARY / REASONER / UTILITY 路由)"]
        Guard["GuardrailChain + SecretRedactor<br/>(INPUT / TOOL / OUTPUT 三阶段护栏)"]
        Bus["DefaultAgentEventBus<br/>(按 TopicId 异步广播)"]
        Trace["AgentTracer<br/>(TraceId / SpanHandle 耗时与错误埋点)"]
    end

    Facade --> L_Actor
    L_Actor --> Core
    Core --> L_IO & L_Timer
    Core -.只读快照.-> L_CB
```

---

## 三、多角色模型路由与熔断器状态机

### 3.1 `ModelRole` 扩展契约

```java
public enum ModelRole {
    /** 主交互脑（Realtime 语音主模型或文本主模型） */
    PRIMARY,
    /** System 2 深度推理与多步规划脑（供 DualBrainCoordinator 异步委派） */
    REASONER,
    /** 轻量快速辅助脑（摘要压缩、记忆巩固、语义意图分类） */
    UTILITY
}
```

### 3.2 `EndpointCircuitBreaker` 状态机

```mermaid
stateDiagram-v2
    [*] --> CLOSED
    CLOSED --> CLOSED : recordSuccess() / consecutiveFailures < threshold(3)
    CLOSED --> OPEN : consecutiveFailures >= 3\n(openUntil = now + 30_000ms)
    OPEN --> HALF_OPEN : now >= openUntil\n(allow 1 probe request)
    HALF_OPEN --> CLOSED : recordSuccess()\n(reset failure count)
    HALF_OPEN --> OPEN : recordFailure()\n(backoff openUntil = now + 60_000ms)
```

### 3.3 `ModelRouter.resolve(...)` 路由决策流

1. **显式覆盖优先级**：`modelOverride` → 插件绑定模型（`perAgentBinding`）→ 角色槽位默认模型（`ModelCapabilitySlot`）。
2. **硬能力校验**：候选模型必须满足 `requirement.requiredCapabilities()` 全集；缺失时尝试同槽位备选健康端点，全部缺失则返回 `ModelResolution.MissingCapability`。
3. **软能力打分**：按 `preferredCapabilities()` 命中数 + 熔断健康态（`CLOSED` > `HALF_OPEN` > `OPEN` 跳过）+ `ModelTier` 排序择优。
4. **回退策略**：当 `ModelRole.REASONER` 未单独配置时，自动优雅回退至 `ModelCapabilitySlot.DEFAULT_CHAT`，保障零额外配置即可开箱使用双脑能力。

---

## 四、三阶段安全护栏（`GuardrailChain`）

```mermaid
flowchart LR
    In["用户输入 / 唤醒事件"] --> G1["Phase.INPUT<br/>全局开关 / 离线门控 / 注入检测"]
    G1 -->|Allow| Exec["模型推理 / 工具调用"]
    G1 -->|Block| Err1["GUARDRAIL_BLOCKED (拦截，零上行)"]
    Exec --> G2["Phase.TOOL<br/>工具参数校验 / 高危域外发检查"]
    G2 -->|Allow| ToolRun["ToolDispatcher 执行"]
    G2 -->|Block| Err2["ToolOutcome.Failure(GUARDRAIL_BLOCKED)"]
    Exec --> G3["Phase.OUTPUT<br/>SecretRedactor 凭据脱敏 / 合规检查"]
    G3 -->|Allow + Sanitized| Out["输出至用户 / 落盘记忆"]
    G3 -->|Block| Err3["清空白输出 + 告警"]
```

---

## 五、公开平台生命周期与快照不可变原则

- `YoAgentPlatform.Builder` 仅配置基础设施选项（`storageRootDir`、`memoryMode`、`memoryEnabled`、`hostPersona`、`plugins`、`extraGuardrails`、`callbackExecutor`）。
- 平台基座初始化默认 Core Memory 时，若未配置 `hostPersona.displayName()`，使用中性占位符 `"Personal Assistant"`，**严禁在基座中硬编码 `"YoBot"` 或 `"灵眸"`**。
- 所有向外部回调的对象（`AgentRuntimeSnapshot`、`AgentSessionSnapshot`、`MediaPerceptionSnapshot`、`WorkingBeliefSnapshot`、`AgentMessage`）必须为 **Java 21 深度不可变 `record`**，集合均以 `List.copyOf` / `Set.copyOf` / `Map.copyOf` 防御性拷贝。
