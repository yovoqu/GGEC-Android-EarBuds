# 模块 04：四维工具分类、MCP 资源与安全治理子系统架构设计

> **包路径**：`com.yovo.biz_agent.model.tool`、`com.yovo.biz_agent.spi`、`com.yovo.biz_agent.internal.kernel.runtime`、`com.yovo.biz_agent.internal.kernel.security`  
> **设计灵感**：Model Context Protocol (MCP) 规范（Tools / Resources / Prompts 三分法 + `ToolAnnotations`）+ 实时双脑工具分级模型

---

## 一、核心原则：严格区分 Tools、Resources 与 Skills

| 概念 | 控制权归属 | 副作用 | 典型场景 | 为什么绝不混用？ |
|---|---|---|---|---|
| **Tools (`ToolExecutor`)** | **模型主动决策**（Model-Controlled） | 允许读/写/外发/执行 | 拍照采集、查设备电量、控制外设、检索/写入记忆、委派深思考 | 过度暴露静态数据为 Tool 会浪费大量 Tool Schema Token 并引发模型误调 |
| **Resources (`ResourceProvider`)** | **应用/上下文按需注入**（App-Controlled） | **严格零副作用**（确定性只读） | `perception://media/latest/image`、设备能力清单、当前上下文配置 | 由 `ContextAssembler` 有界读取并包裹 `<external_resource trust="data_only">`，安全可控 |
| **Skills (`SkillRegistry`)** | **按需渐进披露**（Progressive Disclosure） | 无（结构化操作指南） | 复杂多步场景 SOP、专业工作流规范 | 仅在激活时注入正文，平时仅保留轻量索引 |

---

## 二、四维正交工具分类架构（彻底消灭扁平标签与 `"vision"` 硬编码）

```mermaid
flowchart TB
    Spec["ToolSpec (统一设备无关工具规格)"]
    Spec --> D1["维度 1: ToolCategory (7 大功能域)<br/>COGNITION_MEMORY | MEDIA_PERCEPTION<br/>ENDPOINT_TELEMETRY | ENDPOINT_CONTROL<br/>PERSONAL_DATA | EXTERNAL_SERVICE | AGENT_ORCHESTRATION"]
    Spec --> D2["维度 2: ToolExecutionClass (3 级调度语义)<br/>REFLEX_INLINE (<50ms 极速反射)<br/>INTERACTIVE_TURN (回合阻塞等待)<br/>ASYNC_BACKGROUND (System 2 异步后台)"]
    Spec --> D3["维度 3: ToolAnnotations (MCP 行为注解)<br/>readOnly | destructive | idempotent | openWorld"]
    Spec --> D4["维度 4: ToolRiskTier & ToolOrigin (安全治理与隔离)<br/>TIER_0_READ_ONLY / TIER_1_STATE_MUTATING / TIER_2_CONSEQUENTIAL_HITL<br/>BUILTIN_CORE / AGENT_PRIVATE / HOST_ENDPOINT / EXTERNAL_MCP"]
```

### 2.1 核心 Java 21 契约定义

```java
public enum ToolCategory {
    /** 核心/情景/语义记忆的检索与编辑 */
    COGNITION_MEMORY,
    /** 按需媒体采集与感知（拍照、录片段、截屏、OCR — 完全设备无关） */
    MEDIA_PERCEPTION,
    /** 挂载终端的只读遥测与状态查询（电量、连接状态、佩戴/传感器读数） */
    ENDPOINT_TELEMETRY,
    /** 挂载终端的状态控制与执行动作（启停录音、切换模式、调节设备参数） */
    ENDPOINT_CONTROL,
    /** 本地个人数据读写（日程、笔记、录音摘要、文件检索） */
    PERSONAL_DATA,
    /** 外部网络、第三方 API 与 MCP 服务调用 */
    EXTERNAL_SERVICE,
    /** 智能体内部控制与编排（stay_silent、escalate_to_reasoner、handoff） */
    AGENT_ORCHESTRATION
}

public enum ToolExecutionClass {
    /** 极速反射工具（<50ms，纯内存/控制信号，绝不阻塞实时语音热路径） */
    REFLEX_INLINE,
    /** 回合绑定工具（100ms–5s，挂起当前回合至 TOOL_EXECUTING，回写结果后再回复） */
    INTERACTIVE_TURN,
    /** 长耗时后台任务（立即向 System 1 返回 accepted，交由 System 2 异步执行并回注） */
    ASYNC_BACKGROUND
}

public enum ToolOrigin {
    BUILTIN_CORE,
    AGENT_PRIVATE,
    HOST_ENDPOINT,
    EXTERNAL_MCP
}

public record ToolAnnotations(
        boolean readOnly,
        boolean destructive,
        boolean idempotent,
        boolean openWorld) {

    public static final ToolAnnotations READ_ONLY_LOCAL =
            new ToolAnnotations(true, false, true, false);
    public static final ToolAnnotations STATE_MUTATING_LOCAL =
            new ToolAnnotations(false, false, false, false);
    public static final ToolAnnotations DESTRUCTIVE_LOCAL =
            new ToolAnnotations(false, true, false, false);
    public static final ToolAnnotations READ_ONLY_OPEN_WORLD =
            new ToolAnnotations(true, false, true, true);
    public static final ToolAnnotations ACTION_OPEN_WORLD =
            new ToolAnnotations(false, true, false, true);
}
```

### 2.2 `ToolPolicy` 四维裁决引擎

```java
public record ToolPolicy(
        @NonNull Set<ToolCategory> allowedCategories,
        @NonNull Set<ToolExecutionClass> allowedExecutionClasses,
        @NonNull ToolRiskTier maxRiskTier,
        @NonNull Set<String> deniedToolNames,
        int maxToolRoundsPerTurn)
```

| 预置策略 | 允许域 | 允许执行级 | 最高风险 | 典型适用 Agent |
|---|---|---|---|---|
| `ToolPolicy.PERSONAL_AGENT_FULL` | 全部 7 大域 | 全部 3 级 | `TIER_2_CONSEQUENTIAL_HITL` | `YoBotAgentPlugin`（全能力个人助理） |
| `ToolPolicy.CONVERSATIONAL_STANDARD` | `COGNITION_MEMORY`, `MEDIA_PERCEPTION`, `ENDPOINT_TELEMETRY`, `PERSONAL_DATA`, `EXTERNAL_SERVICE`, `AGENT_ORCHESTRATION` | 全部 3 级 | `TIER_1_STATE_MUTATING` | `GeneralChatPlugin`（常规对话） |
| `ToolPolicy.READ_ONLY_SAFE` | 全部 7 大域 | `REFLEX_INLINE`, `INTERACTIVE_TURN` | `TIER_0_READ_ONLY` | 后台只读分析 / 低权限场景 |
| `ToolPolicy.NONE` | 空集 | 空集 | `TIER_0_READ_ONLY` | `MemoryCuratorPlugin`（确定性工作流） |

---

## 三、`ToolRegistry` 多 Owner 命名空间隔离与热同步

```mermaid
flowchart LR
    subgraph Owners["多命名空间分桶 (DefaultToolRegistry)"]
        O1["owner = builtin.memory<br/>recall_memory / save_memory / update_core / append_core"]
        O2["owner = endpoint.record_wearable<br/>take_photo (MEDIA_PERCEPTION)<br/>get_device_status (ENDPOINT_TELEMETRY)"]
        O3["owner = endpoint.hs_earbuds<br/>toggle_anc (ENDPOINT_CONTROL)"]
        O4["owner = mcp.calendar<br/>list_events (EXTERNAL_SERVICE)"]
    end

    Owners -->|replaceOwnerTools / unregisterOwner| Diff["集合等价比较 (sameToolSet)"]
    Diff -->|有真实变化| Listener["广播 changeListeners"]
    Listener --> RT["RealtimeRunner.onToolsChanged()<br/>热推送 session.update (零断连)"]
```

- **动态过滤链路**：`resolveFor(policy, privateTools, activeModelCapabilities)` →
  1. 校验 `policy.allows(spec)`（域 + 执行级 + 最高风险 + 黑名单）；
  2. 校验 `activeModelCapabilities.containsAll(spec.requiredModelCapabilities())`（如切到不支持视觉的模型，要求 `VISION_IMAGE` 的 `MEDIA_PERCEPTION` 工具自动隐身；切到不支持 `TOOL_CALLING` 的原生全双工模型，工具列表自动置空）；
  3. Agent 私有工具（`ToolOrigin.AGENT_PRIVATE`）优先级高于同名公共工具，并由插件 `RealtimeBehaviorHook.shouldExposeTool(mode, spec)` 按会话模式二次过滤。

---

## 四、`ToolDispatcher` 执行、幂等重试、HITL 与结果截断状态机

```mermaid
stateDiagram-v2
    [*] --> VALIDATE
    VALIDATE --> REJECTED : tool not in allowedExecutors\n(TOOL_NOT_ALLOWED)
    VALIDATE --> GUARDRAIL_CHECK : tool found

    GUARDRAIL_CHECK --> REJECTED : Guardrail(Phase.TOOL) Block\n(GUARDRAIL_BLOCKED)
    GUARDRAIL_CHECK --> AWAITING_HITL : riskTier == TIER_2_CONSEQUENTIAL_HITL\n(publish PendingApproval)
    GUARDRAIL_CHECK --> EXECUTING : TIER_0 / TIER_1

    AWAITING_HITL --> REJECTED : resolveApproval(approved=false)\n(HITL_REJECTED)
    AWAITING_HITL --> EXECUTING : resolveApproval(approved=true, modifiedArgs)

    EXECUTING --> RETRY_BACKOFF : transient Failure & annotations.idempotent()==true\n& attempt == 0 (max 1 retry, 250ms)
    RETRY_BACKOFF --> EXECUTING : attempt = 1

    EXECUTING --> SANITIZE_RESULT : ToolOutcome.Respond / Silence / Handoff
    EXECUTING --> FAILED : ToolOutcome.Failure (non-retryable or attempt >= 1)\n/ TOOL_TIMEOUT / TOOL_EXCEPTION

    SANITIZE_RESULT --> COMPLETED : SecretRedactor 脱敏 +\n超长 JSON 截断 (<= 12,000 chars 保留结构元数据)
    REJECTED --> [*]
    FAILED --> [*]
    COMPLETED --> [*]
```

### 关键执行保障
1. **结果超长截断保护**：当工具返回 JSON 超过 `12,000` 字符时，自动封装为 `{"truncated":true,"originalChars":N,"preview":"..."}`，防止单次工具响应挤爆上下文窗口。
2. **多模态附件路由**：`ToolOutcome.Respond(resultJson, attachments)` 中携带的 `ContentPart.Image` 等附件由消费端（`RealtimeInboundRouter` 或 `TurnExecutionLoop`）按模型能力安全注入，同时不把原始 Base64 混入纯文本日志。
3. **结构化错误零双重编码**：统一由 `ToolOutcome.Failure(errorCode, message)` 透出，经 `JSONObject` 序列化返回给模型，绝不拼接原始 JSON 字符串。
