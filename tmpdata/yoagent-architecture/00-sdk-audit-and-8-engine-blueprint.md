# YoAgent SDK (`:biz_agent`) & AI SDK (`:lib_ai`) 全量架构审查与八大引擎封装总纲

> **版本**：v3.0（八大核心引擎自底向上体系化重构版）  
> **审查范围**：Agent SDK（`biz_agent/src/main/java` 共 203 个文件）+ AI SDK（`lib_ai/src/main/java` 共 277 个文件）  
> **对标基线**：Claude Agent SDK / Anthropic Context Engineering、OpenAI Agents SDK / Responses API、Google ADK / Gemini Live API、LangGraph、MCP Spec (`2025-03-26` / `2025-11-25`)、Agent Skills (`agentskills.io`)、Letta (MemGPT) / Mem0 / Zep (Graphiti)

---

## 一、现状坦诚诊断：八大引擎成熟度评分矩阵

基于逐文件源码审查（而非纸面文档），当前 `:biz_agent` 与 `:lib_ai` 虽然已经完成**平台基座与硬件解耦、三层实时状态机、Document Vault 基础检索**等核心基础建设，但在**体系化 Agent 基座能力**上存在非常明显的薄弱项与简陋项：

| # | 核心引擎 | 当前成熟度 | 源码实证（关键薄弱项与简陋项） | 演进优先级 | 详细设计文档 |
|---|---|---|---|---|---|
| **01** | **Agent Core** | **62 / 100**（可用但割裂） | 1. `TurnRunner` / `RealtimeRunner` / `WorkflowRunner` / `BackgroundLoopRunner` 各自为政，**缺乏统一 `AgentRun` 生命周期状态机、统一 `CancellationScope` 取消树与每 Run Token/步数/耗时预算熔断器**；<br>2. `TurnExecutionLoop` 遇到 `ToolOutcome.Handoff` 和 `EscalateToReasoner` 仅写死假 JSON `{"handoff":"..."}`，**根本未接通真正的多 Agent 交接或 `DualBrainCoordinator`**；<br>3. 缺少一等 **Sub-Agent 委派 (`SubAgentRunner`)** 与结构化角色路由。 | **P0** | [01-agent-core.md](./01-agent-core.md) |
| **02** | **Context Engine** | **55 / 100**（简陋启发式） | 1. `ConversationCompactor` 仅做 `clip(txt, 90)` 字符串截断，**没有 LLM 驱动增量摘要，且每轮从头重算，直接击穿 Prompt Cache**；<br>2. Token 估算全局硬写 `length / 2.5`，未接入真实 `Usage` 闭环与 `:lib_ai` 现成的 `YoTokenCounter`；<br>3. `PromptComposer` 未输出结构化 `PromptBlock(zone, cacheable)`，**导致 Anthropic `cache_control` 从未真正生效**，且对 `discoverableSkills` 参数完全忽略；<br>4. 缺乏工具结果清理（Tool Result Clearing）与超长产物溢出（Artifact Spilling）。 | **P0** | [02-context-engine.md](./02-context-engine.md) |
| **03** | **Memory Engine** | **58 / 100**（向量断路） | 1. `LibAiModelGateway.embed()` **未覆写**（默认抛出 `Embedding not supported`），导致 `MemoryStore.searchVector()` 在生产路径上**实质死代码**；<br>2. `MemoryFact` 缺乏**双时态（Bi-Temporal）有效时间轴与冲突替代（`validFrom`/`validUntil`/`supersededBy`）**，事实更新会造成新旧矛盾共存；<br>3. `WorkingBeliefState` 仅驻留内存（杀进程即丢）；<br>4. `MemoryCuratorPlugin` 依赖简单正则提取，未实现异步 **Sleep-Time LLM 巩固与去重**。 | **P1** | [03-memory-engine.md](./03-memory-engine.md) |
| **04** | **Skill Engine** | **15 / 100**（最严重短板） | 1. `DefaultSkillRegistry` 仅 **55 行**，只是内存 `LinkedHashMap`；<br>2. **零文件/目录发现能力**（无 `SKILL.md` YAML frontmatter 解析，无 `workspace > user > builtin` 优先级）；<br>3. **零渐进式披露闭环**：`PromptComposer.compose()` 接收了 `discoverableSkills` 却**从未渲染**；`TurnRunner.activatedSkills` 永远为空 `Map`，且**没有内置 `activate_skill` / `read_skill_resource` 工具**，LLM 永远无法发现或激活任何 Skill！ | **P0** | [04-skill-engine.md](./04-skill-engine.md) |
| **05** | **Tool Engine** | **64 / 100**（缺治理闭环） | 1. `ToolDispatcher` **零 JSON Schema 参数校验**，LLM 幻觉传错类型/缺字段直接打穿到工具实现；<br>2. `TurnExecutionLoop` 对同轮多工具盲目并行，**未按 `readOnly`（安全并发）vs `mutating`（严格串行）区分调度**；<br>3. **无工具级熔断器（Circuit Breaker）与限流器（Rate Limiter）**；<br>4. HITL 审批缺少超时自动拒签、策略记忆缓存（`ALLOW_ONCE`/`ALLOW_SESSION`/`DENY_ALWAYS`）；<br>5. 工具输出 >12KB 直接硬截断丢数据，缺少**产物溢出引用 URI**。 | **P0** | [05-tool-engine.md](./05-tool-engine.md) |
| **06** | **MCP Adapter** | **5 / 100**（实质空白） | 1. **完全没有真实 MCP 协议栈**：无 JSON-RPC 2.0 编解码、无 Streamable HTTP / SSE / stdio 传输、无 `initialize`/`notifications/initialized` 握手与能力协商；<br>2. 无 `tools/list`、`tools/call`、`prompts/list`、`resources/subscribe`、`sampling/createMessage`、`elicitation/create` 桥接，无 OAuth 2.1 授权与断线重连 FSM；<br>3. 现有 `DefaultResourceRegistry` 仅 **50 行**精确 URI 线性扫描列表，不支持 RFC 6570 模板、订阅通知与健康度管理。 | **P1** | [06-mcp-adapter.md](./06-mcp-adapter.md) |
| **07** | **Workflow Engine** | **25 / 100**（玩具级线性循环） | 1. `WorkflowRunner` 仅 **234 行**单线程线性 `for` 循环，**不支持并行扇出/扇入（Fan-out/Fan-in）、条件路由边、循环子图、子工作流嵌套**；<br>2. `stringifyState()` 将所有状态值做 `String.valueOf()` 强转，**断点恢复直接破坏复杂 JSON/List/数值/布尔类型**；<br>3. `WorkflowContext` 只能调 `MemoryApi`，**节点甚至无法调用 LLM、Tool 或 Sub-Agent**；<br>4. `AwaitApproval` **未发布 `PendingApproval` 到运行快照**，UI 无法感知工作流正在等待审批；无节点级重试/超时/Saga 补偿/取消 API。 | **P1** | [07-workflow-engine.md](./07-workflow-engine.md) |
| **08** | **Model Provider** (`:lib_ai` + Gateway) | **58 / 100**（缺 Gemini & 桥接漏水） | 1. **完全缺失 Google Gemini 厂商适配**：`YoPlatformCatalog` / `YoProtocol` / `YoRealtimeDialect` 均无 Gemini `streamGenerateContent`、Gemini Live `BidiGenerateContent` 及 `SessionResumptionUpdate`/`GoAway` 线协议；<br>2. **Gateway 严重浪费 `:lib_ai` 已有能力**：`ChatRequest.enableReasoning()` 被硬编码 `false` 且在 `LibAiModelGateway` 中完全被丢弃（未映射 `YoThinkingConfig` 与 `reasoning_effort`）；未透传 `cacheControl`；`YoProtocol.RESPONSES` 退化到 `streamViaUnifiedCompletions` **直接丢弃全部 Tools 与图片**；未实现 `embed()` 与 `countTokens()`；`openRealtime()` 忽略 `resumptionHandle`；<br>3. 缺少统一结构化输出（`ResponseSchema` / JSON Schema）与 `429 Retry-After` 冷却路由。 | **P0** | [08-model-provider-lib-ai.md](./08-model-provider-lib-ai.md) |

---

## 二、八大引擎自底向上全景封装架构图

本架构遵循**严格单向依赖 + 六边形端口适配（Ports & Adapters）+ 引擎内部零泄漏**原则，明确划定 `:lib_common` → `:lib_ai` → `:biz_agent`（核心 7 引擎 + 感知/实时扩展 + 独立插件）→ `:app` 的边界：

```mermaid
flowchart TB
    subgraph APP["L4 宿主层 (:app — UI + 薄网关适配器)"]
        UI["Compose UI / 悬浮球 / 审批弹窗 / 记忆工作台"]
        HostAdapter["Host Gateway (:app/provider/biz_agent)<br/>硬件端点能力 -> MediaInputSource / ToolSpec / MCP Endpoint"]
    end

    subgraph PLUGINS["L3 智能体插件层 (:biz_agent/agents/* — 互不依赖, 仅消费 api/spi/model)"]
        P_YoBot["YoBotAgentPlugin (Personal Agent)"]
        P_Chat["GeneralChatPlugin"]
        P_Curator["MemoryCuratorPlugin (Sleep-Time Workflow)"]
    end

    subgraph AGENT_SDK["L2 Agent SDK 公共基座 (:biz_agent — 纯 Java 21 核心内核)"]
        direction TB
        API["Public Facade API (:biz_agent/api + spi + model)<br/>YoAgentPlatform / RunHandle / ConversationApi / WorkflowApi / McpApi / SkillApi / ToolApi"]

        subgraph ORCH["编排与执行层 (Orchestration & Execution)"]
            E1["01 Agent Core<br/>Unified Run FSM / Reasoning Loop / CancellationScope<br/>Dual-Brain S1-S2 / SubAgentRunner / BudgetGovernor"]
            E7["07 Workflow Engine<br/>DAG+Cyclic Graph / Fan-Out-In / Typed Checkpointer<br/>interrupt()/resume() / Retry & Saga Compensation"]
            RT["10 Realtime & Wakeup Engine<br/>3-Tier FSM / 4-Plane Signal / Wakeup & Proactivity"]
        end

        subgraph CAP["能力与状态引擎层 (Capability & Cognitive State)"]
            E2["02 Context Engine<br/>3-Zone PromptBlock / Cache Breakpoint / TokenBudget<br/>Tool-Result Clearing / LLM+Heuristic Compactor / Spill"]
            E3["03 Memory Engine<br/>Working/Episodic/Semantic/Procedural<br/>Bi-Temporal Fact FSM / Hybrid BM25+Vec+Graph RRF"]
            E4["04 Skill Engine<br/>agentskills.io SKILL.md / Multi-Root Discovery<br/>3-Level Progressive Disclosure / activate_skill"]
            E5["05 Tool Engine (唯一工具治理中枢)<br/>4D Taxonomy / JSON Schema Validator / R-W Scheduler<br/>CircuitBreaker & RateLimit / HITL Policy / ArtifactSpill<br/>统一接入: Builtin / Plugin / Host Endpoint / MCP"]
            E6["06 MCP Adapter (Tool Engine 的标准协议接入层)<br/>MCP 2025 Client FSM / Streamable HTTP+SSE+InProcess<br/>JSON-RPC 2.0 / 协议翻译器 -> 注入 Tool Engine & ResourceRegistry"]
            MP["09 Media Perception Hub<br/>MediaInputSource -> Adaptive Processor -> PerceivedFrame"]
        end

        PORTS["Internal Port Seams (:biz_agent/internal/port)<br/>ModelGatewayPort / EmbeddingPort / TokenCounterPort / McpTransportPort / StorePorts"]
    end

    subgraph BRIDGE["L1-B Android 平台薄壳 (:biz_agent/internal/android)"]
        Gateway["LibAiModelGateway / LibAiProviderCatalogAdapter / AndroidKeepAlive / SqliteStorage / OkHttpMcpTransport"]
    end

    subgraph AI_SDK["L1-A AI SDK — 08 Model Provider (:lib_ai)"]
        direction TB
        Catalog["YoPlatformCatalog & CapabilityRouter<br/>ModelSpec / Slot Inference / Rate-Limit Cooldown"]
        Protocols["Unified Protocol Adapters<br/>OpenAI (Responses / Chat / Realtime GA & Live)<br/>Anthropic (Messages / Extended Thinking / CacheControl)<br/>Google Gemini (GenerateContent / ContextCache / Gemini Live)<br/>Qwen / DeepSeek / OpenAI-Compatible"]
        Retrieval["Embeddings / Rerank / TokenCounter / Files / Speech / Media"]
        NetPort["AiNetworkPort (HTTP / SSE / WebSocket)"]
    end

    subgraph COMMON["L0 基础设施层 (:lib_common)"]
        Net["OkHttp / TLS / DNS / Logging / Dispatchers"]
    end

    UI --> API
    HostAdapter --> API
    PLUGINS -->|仅依赖 api/spi/model| API
    API --> ORCH
    ORCH --> CAP
    E6 -->|注册远程工具/资源| E5
    E4 -->|注入披露目录与激活正文| E2
    E3 -->|检索记忆注入| E2
    E5 -->|产物溢出引用| E2
    E1 --> PORTS
    E2 --> PORTS
    E3 --> PORTS
    E6 --> PORTS
    E7 --> E1
    E7 --> E5
    PORTS -.依赖反转实现.-> BRIDGE
    BRIDGE --> AI_SDK
    AI_SDK --> NetPort
    NetPort --> COMMON
```

---

## 三、严格的包封装规范与依赖门禁设计

为了杜绝“架构图清晰、代码一写就互相 import 串味”的老问题，八大引擎必须严格落实**包级封装（Package-Private by Default）+ Port 依赖反转 + Gradle 编译期门禁**：

### 3.1 `:biz_agent` 目标包结构封装契约

| 引擎 | Public API / Model / SPI（对外暴露最小集合） | Internal 实现包（对外部模块与跨引擎不可见） | 唯一允许的跨引擎通信方式 |
|---|---|---|---|
| **01 Agent Core** | `api/RunApi`, `api/ConversationApi`, `model/run/*`, `spi/AgentPlugin`, `spi/SubAgentSpec` | `internal/kernel/core/*` (`RunCoordinator`, `CancellationScope`, `BudgetGovernor`, `ReasoningLoop`, `SubAgentRunner`, `DualBrainCoordinator`) | 通过 `internal/port/*` 接口调用其他引擎，不直接持有其他引擎具体类 |
| **02 Context Engine** | `model/context/*` (`PromptBlock`, `ContextBudget`, `ArtifactRef`), `spi/InstructionProvider` | `internal/kernel/context/*` (`ContextEngineImpl`, `PromptComposer`, `ToolResultCleaner`, `IncrementalCompactor`, `ArtifactSpillStore`) | 暴露 `ContextPort` 给 Agent Core；通过 `TokenCounterPort` / `ModelGatewayPort` 调用摘要与计费 |
| **03 Memory Engine** | `api/MemoryApi`, `model/memory/*` | `internal/kernel/memory/*` (`MemoryEngineImpl`, `BiTemporalFactStore`, `EmbeddingWorker`, `HybridMemoryRetriever`, `SleepTimeConsolidator`) | 暴露 `MemoryPort`；通过 `EmbeddingPort` + `ModelGatewayPort` 异步向量化与巩固 |
| **04 Skill Engine** | `api/SkillApi`, `model/skill/*`, `spi/SkillSource` | `internal/kernel/skill/*` (`SkillEngineImpl`, `SkillMarkdownParser`, `MultiRootSkillScanner`, `SkillActivationTools`) | 暴露 `SkillPort` 给 Context Engine；自动向 Tool Engine 注册内置 `activate_skill` / `read_skill_resource` |
| **05 Tool Engine** | `api/GovernanceApi`, `model/tool/*`, `spi/ToolExecutor` | `internal/kernel/tool/*` (`ToolRegistryImpl`, `JsonSchemaValidator`, `ToolExecutionScheduler`, `ToolCircuitBreaker`, `HitlPolicyEngine`, `ToolDispatcher`) | 暴露 `ToolPort` 给 Agent Core / Workflow Engine；通过 `ArtifactSpillPort` 卸载大载荷 |
| **06 MCP Adapter** | `api/McpApi`, `model/mcp/*`, `spi/McpAuthProvider` | `internal/kernel/mcp/*` (`McpClientManager`, `McpServerSessionFsm`, `JsonRpcCodec`, `McpToolBridge`, `McpResourceBridge`, `McpSamplingBridge`, `McpElicitationBridge`) | 通过 `McpTransportPort` 对接 Android 网络层；将发现的工具/资源/提示词桥接至 `ToolPort` / `ResourcePort` |
| **07 Workflow Engine** | `api/WorkflowApi`, `model/workflow/*`, `spi/WorkflowGraph` | `internal/kernel/workflow/*` (`WorkflowEngineImpl`, `GraphValidator`, `SuperstepScheduler`, `TypedCheckpointCodec`, `RetryCompensationPolicy`) | 通过 `WorkflowRuntimePorts`（聚合 `ModelGatewayPort`、`ToolPort`、`MemoryPort`、`SubAgentPort`、`ApprovalPort`）执行节点 |
| **08 Model Provider** | `:lib_ai` 公共 `api/*`, `catalog/*`, `chat/*`, `messages/*`, `responses/*`, `gemini/*`, `realtime/*`, `retrieval/*` | `:lib_ai/internal/*` + `:biz_agent/internal/android/model/*` | `:biz_agent` 内核仅见 `ModelGatewayPort` / `EmbeddingPort` / `TokenCounterPort`；**零 import `com.yovo.lib_ai.*`** |

### 3.2 新增与强化的 Gradle 编译期门禁（由 8 项扩展至 10 项）

在现有 8 项门禁基础上，建议追加 2 项架构防腐蚀门禁：
- **`checkBizAgentEngineIsolation`（第 9 项）**：校验 `internal/kernel/<engineA>` 严禁直接 import `internal/kernel/<engineB>` 的具体实现类（仅允许依赖 `internal/port/*` 与 `model/*`、`spi/*`），强制八大引擎彻底解耦。
- **`checkLibAiNoBusinessTerms`（第 10 项）**：确保 `:lib_ai` 保持 100% 纯 AI 协议传输层，严禁渗入 Agent/Memory/Skill/Workflow/设备业务词汇。

---

## 四、全套文档导航索引（00–11）

### 核心八大引擎自底向上规格书（01–08）
| 编号 | 引擎文档 | 核心交付物 |
|---|---|---|
| **00** | [00-sdk-audit-and-8-engine-blueprint.md](./00-sdk-audit-and-8-engine-blueprint.md) | 全量源码审查报告、成熟度评分、八大引擎全景图与分阶段路线图（本文档） |
| **01** | [01-agent-core.md](./01-agent-core.md) | 统一 `AgentRun` 生命周期 FSM、Reasoning Loop、执行调度、预算熔断、大小脑协同、Sub-Agent 与 Handoff |
| **02** | [02-context-engine.md](./02-context-engine.md) | 三区结构化 `PromptBlock`、Prompt Cache 断点、精确 Token 预算、Tool Result Clearing、LLM+启发式增量压缩 FSM |
| **03** | [03-memory-engine.md](./03-memory-engine.md) | 四层记忆体系、双时态事实冲突消解 FSM、实时 Embedding 管线、BM25+Vector+Graph RRF 检索、Sleep-Time 巩固 |
| **04** | [04-skill-engine.md](./04-skill-engine.md) | `agentskills.io` `SKILL.md` 规范、多根发现与覆写优先级、三阶渐进式披露 FSM、`activate_skill`/`read_skill_resource` 与安全策略 |
| **05** | [05-tool-engine.md](./05-tool-engine.md) | 四维工具模型、JSON Schema 校验器、读写并发调度器、工具级熔断/限流、HITL 审批策略缓存 FSM 与产物溢出 |
| **06** | [06-mcp-adapter.md](./06-mcp-adapter.md) | MCP 2025-11-25 协议栈、Streamable HTTP/SSE/stdio、Client-Server 握手生命周期 FSM、五大原语桥接与 OAuth 2.1 |
| **07** | [07-workflow-engine.md](./07-workflow-engine.md) | DAG+循环+并行扇出/扇入状态图、Superstep 执行调度、强类型 Checkpoint、节点重试/Saga 补偿与一等 `interrupt()` HITL |
| **08** | [08-model-provider-lib-ai.md](./08-model-provider-lib-ai.md) | `:lib_ai` 统一多厂商协议栈（GPT / Claude / Gemini / Qwen / DeepSeek）、Gemini Live `GoAway`/续传、推理与缓存打通、连接与熔断 FSM |

### 专项领域与垂直插件伴生设计（09–11）
| 编号 | 专项文档 | 核心覆盖范围 |
|---|---|---|
| **09** | [09-media-perception-pipeline.md](./09-media-perception-pipeline.md) | 统一媒体感知管线（`MediaInputSource` → `MediaPerceptionHub` → `MediaProcessor` SPI，零设备/视觉硬耦合） |
| **10** | [10-realtime-and-wakeup-fsm.md](./10-realtime-and-wakeup-fsm.md) | 三层正交实时流状态机（3×4×3×4）、四平面 `SessionSignal`、90s 热保温与独立 `:app` GGEC Bot 7 态表现层 |
| **11** | [11-yobot-personal-agent-and-host-integration.md](./11-yobot-personal-agent-and-host-integration.md) | `YoBotAgentPlugin` Personal Agent 插件规范与 `:app` 宿主/硬件边界收敛 |

---

## 五、P0 / P1 / P2 分阶段落地路线图

| 阶段 | 目标引擎 | 核心落地项（按依赖自底向上） | 预期收益 |
|---|---|---|---|
| **Phase P0（补齐最致命短板，打通端到端主链路）** | **08 Model Provider** → **04 Skill** → **05 Tool** → **02 Context** → **01 Agent Core** | 1. **Model Provider**：新增 Google Gemini（GenerateContent + Gemini Live + `SessionResumptionUpdate`/`GoAway`）；修复 `LibAiModelGateway` 丢弃 `enableReasoning`/`cacheControl`/Responses Tools/`embed()`/`countTokens()` 的 5 个断点；<br>2. **Skill Engine**：实现 `SKILL.md` 解析器 + 多根发现 + 渲染 Level 1 目录 + 注册 `activate_skill`/`read_skill_resource`；<br>3. **Tool Engine**：前置 JSON Schema 校验 + `readOnly` 并行 / `mutating` 串行调度 + 熔断器 + Artifact Spill；<br>4. **Context Engine**：`PromptBlock` 三区缓存断点 + 工具结果清理 + 可持久化 LLM/启发式双轨压缩；<br>5. **Agent Core**：统一 `AgentRun` 生命周期 + `CancellationScope` + `BudgetGovernor` + 真正打通 `Handoff`/`EscalateToReasoner`。 | 彻底消除“纸面有设计、链路未接通”的断层；Prompt Cache 命中率提升 60%+；支持 GPT/Claude/Gemini 三大旗舰生态。 |
| **Phase P1（构建生产级协议与编排能力）** | **06 MCP Adapter** → **07 Workflow** → **03 Memory** | 1. **MCP Adapter**：完整实现 MCP 2025 Streamable HTTP + JSON-RPC 2.0 + Server 生命周期 FSM + Tools/Resources/Prompts/Elicitation 桥接；<br>2. **Workflow Engine**：升级为强类型状态图 + 并行扇出扇入 + `WorkflowRuntimePorts` + 一等 `interrupt()` 接入 `PendingApproval`；<br>3. **Memory Engine**：接通实时 `EmbeddingWorker` + 双时态事实冲突消解 + LLM Sleep-Time 巩固工作流。 | 实现真正可对接外部生态的 MCP 客户端、工业级持久化多步骤编排和零幻觉双时态个人记忆。 |
| **Phase P2（高阶自治与企业级可观测）** | **全引擎协同** | 1. MCP `Sampling` + OAuth 2.1 客户端元数据自动授权 + stdio（桌面/调试）；<br>2. Multi-Agent `SubAgentRunner` 独立上下文隔离与并行研究工作流；<br>3. 全链路 OpenTelemetry Span 导出与端侧 Cost/Latency 自适应模型路由。 | 达到与 Claude Agent SDK / Google ADK / LangGraph 同等级别的端云一体 Personal Agent 操作系统基座。 |
