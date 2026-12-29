# YoAgent Harness & YoBot Personal Agent 完整目标架构设计蓝图

> **架构范围**：四层严格单向依赖 · 9 引擎统一 Harness · 五大核心架构原则 · 统一单一 PA · 双记忆存储解耦 · 多穿戴 Device Node 联邦 · ACP 协议缝  
> **适用范围**：`:lib_ai`（L0 模型协议层）、`:biz_agent`（L1 YoAgent Harness 通用内核 + L2 `YoBot` Personal Agent）、`:lib_device_skill` & `:biz_ggec_*`（L3 热插拔 Device Node）、`:app`（L3 宿主编排、薄适配网关与 UI 表现层）

---

## 一、总体四层全景与 9 引擎架构图

系统采用**严格单向依赖 + 六边形端口适配（Ports & Adapters）+ 引擎间零实现耦合**的四层架构，在 Android 端侧完整承载纯 Java 21 **9 引擎 `YoAgent Harness`**（多模态接口 → Agent Harness 执行核 → Context / Memory / Skill / Tool / Workflow / **Policy Engine** / MCP Adapter → Model Gateway & `:lib_ai` → External Services），将多形态穿戴硬件抽象为热插拔 `Device Node`，并预留标准 **ACP（Agent Client Protocol）** 协议缝支持未来端云与桌面协同。

```mermaid
flowchart TB
    subgraph L3_HOST["L3 多模态接口、宿主与穿戴边缘层 (:app + :lib_device_skill + :biz_ggec_*)"]
        direction TB
        UI["UI 表现层 (:app/ui)\nGGEC Bot 8 态视觉 x 结构化中间态 x 双脑并行条 / 对话与通话 / HITL 审批 / 记忆工作台 / Activity View"]
        HostDomain["宿主纯 Java 领域编排 (:app/domain/ai/session)\n跨模式会话编排 / 多节点主音频主视觉主控制仲裁 FSM / 音频焦点单所有权策略"]
        HostProvider["薄适配网关层 (:app/provider/biz_agent/*)\nruntime / realtime / chat / node / governance / catalog"]
        subgraph NODES["热插拔 Device Node 联邦 (role: node)"]
            NodePendant["AI 吊坠节点\n(AV 感知流 + 拍照/滑盖/信息 Tool + SKILL.md)"]
            NodeHs["HS 耳机节点\n(通信音频 + 电量/开关 Tool + SKILL.md)"]
            NodeWy["WY 耳机节点\n(通信音频 + 电量/信息 Tool + SKILL.md)"]
            NodeFuture["未来穿戴/手机系统节点\n(日程/通知/搜索/手表/眼镜)"]
        end
    end

    ACP[["ACP 控制面协议缝 (JSON-RPC 2.0: session/prompt, session/update, session/request_permission)"]]

    subgraph L2_PA["L2 Personal Agent 插件层 (:biz_agent/agents/* — 互不依赖, 仅消费 api/spi/model)"]
        YoBot["YoBotAgentPlugin (agent.yobot — 唯一 Personal Agent)\n统一承接 Text / Realtime Voice / Ambient Companion / Proactive Background\n分层人格 + 记忆工作台规则 + 双轨主动关怀 + Sentinel 信任策略 + Activity View 语义"]
    end

    subgraph L1_HARNESS["L1 YoAgent Harness 9 引擎通用运行时底座 (:biz_agent — 纯 Java 21 内核)"]
        direction TB
        Facade["Public Facade API (:biz_agent/api + spi + model)\nRunApi / ConversationApi / RealtimeChannelApi / MemoryApi / SkillApi / McpApi / WorkflowApi / WakeupApi / ModelRoutingApi / GovernanceApi"]

        subgraph ORCH["编排、多模态实时与工作流平面"]
            E01["Engine 1 · 01 执行与编排核心 (core)\nRunCoordinator + ReasoningLoop (12 态 FSM) + SessionLaneQueue\nPauseGate + RunCheckpointStore + BudgetGovernor + SubAgentRunner + DualBrainCoordinator"]
            E07["Engine 7 · 07 工作流与主动性引擎 (workflow)\nSuperstepWorkflowEngine (DAG+循环+并行+Saga+interrupt)\nHeartbeatScheduler + CronScheduler + ProactivityEngine"]
            E08["Engine 8 · 08 实时媒体与唤醒引擎 (realtime)\n3 层正交 FSM (3x4x3x4) + turnEpoch 原子打断\nMediaPerceptionHub + WakeupEngine + Live/Realtime 能力适配"]
        end

        subgraph CAP["认知、能力、协议与一等策略治理平面"]
            E02["Engine 2 · 02 上下文与产物引擎 (context)\n三区存储隔离 / Zone A-B-C PromptBlock / 缓存锚定清理\nCalibratedTokenMeter / 增量与紧急压缩 / ArtifactSpillStore"]
            E03["Engine 3 · 03 记忆引擎与双存储 (memory)\n四层认知记忆 / 双时态冲突消解 / AsyncEmbeddingWorker / SleepTimeConsolidator\nMemoryStorageBackend SPI (Markdown 默认 / SQLite 可选)"]
            E04["Engine 4 · 04 技能引擎 (skill)\nagentskills.io SKILL.md / 6 级多根发现 / 三阶渐进披露\nactivate_skill + read_skill_resource 路径沙箱"]
            E05["Engine 5 · 05 工具治理引擎 (tool)\n唯一 ToolPort / 4D 模型 / JSON Schema / 读写屏障\n熔断限流 / HitlPolicyEngine 票据 / 幂等命名空间"]
            E09P["Engine 9 · 05 一等策略治理引擎 (policy + security)\nPolicyPort / DefaultPolicyEngine / 7 PolicyPhase\n单一 RuntimeFlags / GuardrailChain / SecretRedactor / PolicyAuditStore"]
            E06["Engine 6 · 06 MCP 协议适配器 (mcp)\nMCP 2025 Streamable HTTP + 独立 SSE 池 / OAuth 2.1\nTools / Resources(RFC 6570) / Prompts / Elicitation / Sampling"]
        end

        Ports["Internal Port Seams (:biz_agent/internal/port)\nModelGatewayPort / ModelRoutingPort / PolicyPort / ToolPort / ContextPort / MemoryPort / SkillPort / SubAgentPort / WorkflowPort / McpTransportPort"]
    end

    subgraph L1_ANDROID["L1-B Android 平台薄适配壳 (:biz_agent/internal/android)"]
        ModelBridge["09 LibAiModelGateway & Provider 桥接\n(5 角色模型槽 / 跨厂商协议保真 / 429 Retry-After / 异步图片压缩)"]
        McpHttp["StreamableHttpMcpTransport (OkHttp)"]
        AssetSkill["AndroidAssetSkillSource"]
        SqliteBackend["SqliteHybridStorageBackend (可选)"]
        Fgs["AgentForegroundService + AndroidAudioFocusGuard"]
    end

    subgraph L0_AI["L0 AI 协议传输 SDK (:lib_ai — 100% 纯 AI 协议, 零业务词)"]
        Catalog["YoPlatformCatalog & YoModelCategory (REALTIME vs LIVE 严格隔离)"]
        Codecs["OpenAI (Responses/Chat/Realtime/Live) | Anthropic (Messages)\nGoogle Gemini (GenerateContent/Live) | DeepSeek | Qwen"]
        Aux["Embeddings / Rerank / TokenCounter / Speech / UsageLedger"]
    end

    EXT["External Services\n(LLM / Realtime / Live APIs, Remote MCP Servers, Cloud Tools)"]

    UI --> HostDomain
    HostDomain --> HostProvider
    NODES --> HostProvider
    HostProvider --> ACP
    ACP --> Facade
    YoBot --> Facade
    Facade --> ORCH
    ORCH --> CAP
    E06 --> E05
    E06 --> E04
    E05 --> E09P
    E01 --> E09P
    E07 --> E09P
    E04 --> E02
    E03 --> E02
    E05 --> E02
    E07 --> E01
    E07 --> E05
    CAP --> Ports
    ORCH --> Ports
    Ports -.实现.-> L1_ANDROID
    ModelBridge --> L0_AI
    McpHttp --> EXT
    L0_AI --> EXT
```

### 1.1 五大核心架构原则（Five Core Architectural Principles）

1. **模型无关运行时底座（Model-Agnostic Harness）**：L1 内核全链路通过 `ModelGatewayPort`、`ModelRoutingPort` 与 5 类标准模型角色槽（`DEFAULT_REALTIME` / `DEFAULT_CHAT` / `DEFAULT_REASONER` / `DEFAULT_FAST_UTILITY` / `DEFAULT_EMBEDDING`）解耦底层厂商协议；切换 OpenAI（Responses / Chat / Realtime / Live）、Anthropic Messages、Google Gemini（Content / Live）、DeepSeek、Qwen 或混合路由零侵入上层引擎与 Agent 插件。
2. **长程记忆与瞬态上下文严格分离（Memory vs Context Separation）**：持久化认知记忆（`MemoryEngine`：四层认知金字塔、双时态事实、向量/图谱检索与 Sleep-Time 离线巩固）与单回合工作上下文（`ContextEngine`：`Zone A/B/C` 前缀稳定 Prompt 装配、缓存锚定清理、Token 计量、增量与紧急压缩、`ArtifactSpillStore` 卸载）物理隔离、职责正交，确保上下文压缩绝不破坏用户可见记录或长期记忆真相源。
3. **本地工具治理与远端协议适配分离（Tool vs MCP Separation）**：所有可执行工具（内置、插件、热插拔 Device Node、远端 MCP）100% 收敛至唯一 `ToolPort` + `PolicyPort` 治理流水线（4D 风险模型、JSON Schema 校验、读写屏障、熔断限流、HITL 审批与脱敏审计）；`MCP Adapter` 仅作为标准传输与协议桥接层，负责将远端 MCP Server 的 Tools / Resources / Prompts / Elicitation / Sampling 映射入本地统一契约，绝不绕过本地安全与策略门禁。
4. **确定性编排工作流与渐进式技能分离（Workflow vs Skill Separation）**：`SuperstepWorkflowEngine` 专职强类型、可检查点持久化、支持循环/并行/多中断/Saga 补偿的确定性执行图；`SkillEngine` 专职符合 `agentskills.io` `SKILL.md` 标准的程序性知识发现与三阶渐进式披露。工作流管“确定性控制流”，技能管“按需加载的领域方法论”，边界清晰互不替代。
5. **统一 12 态 Harness 生命周期原语（Unified Harness Lifecycle）**：所有推理任务统一受控于 12 态 `AgentRunState` 状态机与完整控制原语——**Timeout**（单步超时 `stepTimeoutMs` + 墙钟上限 `maxWallTimeMs`）、**Retry**（首字前抖动指数退避 `RETRY_BACKOFF` + 健康端点 Failover + `CONTEXT_LENGTH` 紧急压缩自愈）、**Cancel**（父子 `CancellationScope` 级联 + 悬空 `tool_call_id` 原子清理）、**Pause & Resume**（`PauseGate` + `RunCheckpointStore` 持久化检查点 + 恢复备注注入）、**HITL**（审批挂起与 `PAUSED` 态同步冻结墙钟、超时安全拒签唤醒）、**Steer**（运行中纠偏指令 `STEER` 下一推理步动态注入）。

---

## 二、三层职责黄金边界矩阵

| 架构维度 | L1 Agent Harness（`:biz_agent` 通用运行时底座） | L2 Personal Agent（`YoBot` 本体，`agent.yobot`） | L3 Host / Wearable Edge Layer（`:app` + Device Nodes） |
|---|---|---|---|
| **核心定位** | 领域无关的运行时内核 | 面向个人的唯一 PA 认知与代理本体 | 用户的感官、四肢、实时传输通道与 UI 宿体 |
| **执行与状态机** | `RunCoordinator`、`ReasoningLoop`、`SessionLaneQueue`、`SuperstepWorkflowEngine`、隔离线程池、`CancellationScope` | 跨通道意图路由（快聊/深思/后台研究）、子代理分工、个人目标与任务收敛 | 会话与多节点仲裁状态机、音频采集/回放、BLE 链路、断网监听、前台保活、UI 渲染 |
| **上下文与缓存** | 三区 `PromptBlock`、Cache 断点规划、`CalibratedTokenMeter`、工具清理、增量压缩、`ArtifactSpillStore` | `SOUL`/`USER`/`ACTIVE_CONTEXT` 内容策略、分通道表达风格、个人记忆切片偏好 | 原始音视频帧预处理、图像分辨率初筛、本地静音过滤 |
| **记忆与存储** | `MemoryService`、`BiTemporalConflictResolver`、`AsyncEmbeddingWorker`、`SleepTimeConsolidator`、`MemoryStorageBackend` SPI | 生活记忆本体、Living Profile 字段语义、个人遗忘与隐私分级规则 | 存储目录管理、导出/备份、权限与本地隐私开关 |
| **工具/技能/协议** | 唯一 `ToolPort`、`SkillEngineImpl`、`ToolNamespaceResolver`、`McpClientManager`、ACP 协议缝 | 个人能力编排、夜间技能提炼策略、个人领域 `SKILL.md` | 热插拔 Device Node（可执行 Tool + 动态 `SkillSource`）、手机系统能力适配器 |
| **安全与策略治理** | 一等 `PolicyPort` / `DefaultPolicyEngine`（7 `PolicyPhase` + 单一 `RuntimeFlags`）、确定性 Sentinel 评估链、`GuardrailChain`、`SecretRedactor`、`HitlPolicyEngine` 与 `PolicyAuditStore` | 个人信任策略（后台只读、外发/涉财/改设置确认等级） | 手机确认弹窗、指纹/生物认证、耳机物理按键确认与策略审计视图 |
| **主动性与后台** | 通用 `HeartbeatScheduler`、`CronScheduler`、`ProactivityEngine` 仲裁原语 | 晨报/会议提醒/环境异常关怀策略与免打扰偏好 | `ForegroundService` / `WorkManager`、系统通知渠道投递、低功耗唤醒 |

---

## 三、十大不可妥协架构不变量

1. **单会话串行泳道（Single-Lane Serialization）**：同一逻辑会话任意时刻最多一个活跃状态写者，新输入经 `INTERRUPT` / `STEER` / `FOLLOWUP` 队列显式裁决。
2. **三区存储物理隔离（Partitioned Stores）**：`Visible Chat Transcript`、`Model Working Context` 与 `Durable Memory / Skill Store` 物理隔离，压缩与清理绝不破坏用户可见记录。
3. **前缀绝对稳定（Static-First Prompt Prefix Stability）**：`Zone A` 冻结不变；工具清理与压缩以稳定检查点为锚点执行，保护多厂商 KV Prompt Cache。
4. **Sentinel 确定性门禁与后台只读（Read-Only Background & Egress Gate）**：权限裁决在 LLM 循环外部执行；无人值守后台默认只读；高危写操作挂起等待人类确认；真实凭证永不进入模型上下文。
5. **超步持久化与调用幂等（Durable Supersteps & Idempotency）**：Turn/Superstep 边界强类型落盘；副作用工具强制幂等键；消息历史中永不出现悬空 `tool_call_id`。
6. **快媒体面与慢认知面分离（Fast Media vs Slow Cognitive Plane）**：音频流、VAD、Barge-In 与帧级队列清空在毫秒级独立运行，绝不被慢工具、记忆巩固或网络抖动阻塞。
7. **离线潜意识巩固（Sleep-Time Asynchronous Consolidation）**：记忆提炼、双时态消解、向量构建与技能抽象全部异步离线推进，零阻塞前台交互。
8. **隔离委派与大载荷卸载（Subagent Isolation & Artifact Offloading）**：高噪音探索、长日志与定时任务在独立上下文运行；超大载荷落盘 `ArtifactSpillStore`，主循环仅保留引用与摘要。
9. **协议化宿主与节点边界（Protocolized Host / Device Node Boundary）**：Harness 零硬件与品牌词；多穿戴硬件以标准热插拔 `Device Node` 接入，并通过 ACP 契约解耦 Host 与 Harness。
10. **默认静默与可解释可逆（Silent-by-Default Proactivity & Inspectable Agency）**：主动检查无高价值事件输出 `HEARTBEAT_OK` 静默丢弃；一切工具调用、记忆变更与主动行为均入 Activity View，支持审查、撤销与级联遗忘。

---

## 四、目标包结构与 12 项编译期自动化架构门禁

### 4.1 `:biz_agent` 严格包封装拓扑

```text
com.yovo.biz_agent/
├── YoAgentPlatform.java                  # 唯一对外装配门面（builder + 窄职责 ISP 句柄）
├── api/                                  # 公开控制面契约（Run/Conversation/Realtime/Memory/Skill/Tool/Mcp/Workflow/Wakeup/ModelRouting/Governance/Acp）
├── spi/                                  # 公开扩展契约（AgentPlugin/AgentSpec/SkillSource/ToolExecutor/MemoryStorageBackend/AmbientPolicySpi/...）
├── model/                                # 不可变值对象与枚举（run/session/context/memory/skill/tool/policy/mcp/workflow/media/wakeup/model/cognition/acp）
├── agents/
│   └── yobot/                            # L2 唯一 Personal Agent 插件（仅 YoBotAgentPlugin 为 public，其余包私有）
└── internal/
    ├── port/                             # 引擎间唯一合法通信端口（ModelGatewayPort/ModelRoutingPort/PolicyPort/ToolPort/ContextPort/MemoryPort/SkillPort/SubAgentPort/WorkflowPort/McpTransportPort）
    ├── kernel/                           # 纯 Java 21 核心内核（9 大引擎 + 协议与认知强封装隔离包）
    │   ├── core/                         # Engine 1: 01 Execution Core (12-State FSM / PauseGate / RunCheckpointStore / SubAgentRunner)
    │   ├── context/                      # Engine 2: 02 Context & Artifact Engine
    │   ├── memory/                       # Engine 3: 03 Memory Engine + DocumentVaultMemoryEngine（默认纯文本实现）
    │   ├── skill/                        # Engine 4: 04 Skill Engine
    │   ├── tool/                         # Engine 5: 05 Tool Governance & HitlPolicyEngine
    │   ├── policy/                       # Engine 9: 05 First-Class Policy Engine (DefaultPolicyEngine / PolicyAuditStore)
    │   ├── security/                     # GuardrailChain / SecretRedactor（由 Policy Engine 统一编排）
    │   ├── mcp/                          # Engine 6: 06 MCP Protocol Adapter
    │   ├── workflow/                     # Engine 7: 07 Superstep Workflow & Proactivity Engine
    │   ├── realtime/                     # Engine 8: 08 Realtime 3-Tier FSM, MediaPerceptionHub & WakeupEngine
    │   ├── cognition/                    # DualBrainCoordinator / WorkingBeliefState
    │   ├── model/                        # ModelRouter (实现 ModelRoutingPort)
    │   └── acp/                          # ACP JSON-RPC 2.0 协议映射器
    └── android/                          # L1-B 薄 Android 适配壳
        ├── model/                        # 09 LibAiModelGateway / ClientPool / ErrorMapper / Embedding & Token Adapters
        ├── mcp/                          # StreamableHttpMcpTransport (独立 SSE 池)
        ├── skill/                        # AndroidAssetSkillSource
        ├── storage/sqlite/               # SqliteHybridStorageBackend（可选 SQLite 实现）
        ├── service/                      # AgentForegroundService / AndroidKeepAliveHost
        ├── audio/                        # AndroidAudioFocusGuard
        └── log/                          # AgentLogAdapter
```

### 4.2 12 项编译期自动化架构门禁

| # | Gradle 门禁任务 | 强制约束 |
|---|---|---|
| 1 | `checkBizAgentCorePureJava` | `api/spi/model/agents/internal/port/internal/kernel` 保持 100% 纯 Java 21，严禁 import `android.*`、`com.yovo.lib_ai.*`、`com.yovo.lib_common.*` |
| 2 | `checkBizAgentPublicBoundary` | `api/spi/model/agents` 严禁 import `internal.*`；外部模块严禁 import `biz_agent.internal.*` |
| 3 | `checkBizAgentEncapsulation` | 每个 `agents/<feature>` 包最多暴露 1 个 `public *Plugin` 类，其余协作者一律包私有 |
| 4 | `checkBizAgentFeatureIsolation` | 平台基座严禁 import `agents.*`；`agents/<A>` 严禁 import `agents/<B>` |
| 5 | `checkBizAgentNoDeviceTerms` | `:biz_agent` 全模块零硬件/设备/品牌词汇 |
| 6 | `checkBizAgentPerceptionDecoupling` | 实时/回合/唤醒内核仅依赖 `MediaPerceptionPort` / `MediaInputSource`，不耦合具体模态处理器 |
| 7 | `checkBizAgentExplicitImports` | 全模块禁止通配符 `import .*` |
| 8 | `checkBizAgentLogSeam` | 全模块日志统一经 `AgentLogger` → `AgentLogAdapter` |
| 9 | `checkBizAgentEngineIsolation` | `internal/kernel/<engineA>` 严禁直接 import `internal/kernel/<engineB>` 实现类，跨引擎通信必须走 `internal/port/*` |
| 10 | `checkLibAiPublicBoundary` | `:lib_ai` 全部公开根包（含 `retrieval/`、`media/`）零 import `internal.*`、`okhttp3.*`、`okio.*` |
| 11 | `checkLibAiNoBusinessTerms` | `:lib_ai` 100% 纯 AI 协议传输层，零 Agent/PA/Memory/Skill/Workflow/设备词汇 |
| 12 | `checkAppProviderThinAdapter` | `:app/provider/*` 仅做类型翻译与生命周期转发，零状态机枚举、零持久化仓库写入、零跨 provider 目录相互引用 |

---

## 五、全套蓝图文档索引（01–11）

| 编号 | 模块文档 | 核心内容 |
|---|---|---|
| **01** | [01-execution-and-orchestration-core.md](./01-execution-and-orchestration-core.md) | 统一执行核 `RunCoordinator` + `ReasoningLoop`（12 态生命周期 FSM）、`PauseGate` + `RunCheckpointStore`、步超时/退避重试/紧急压缩自愈、`SessionLaneQueue`（`INTERRUPT`/`STEER`/`FOLLOWUP`）、隔离线程池拓扑、`BudgetGovernor`（HITL/PAUSED 墙钟冻结）、`SubAgentRunner`（跨线程显式深度与预算传播）与 `DualBrainCoordinator` |
| **02** | [02-context-and-artifact-engine.md](./02-context-and-artifact-engine.md) | 三区存储隔离、`Zone A/B/C` 前缀稳定 `PromptBlock`、多厂商缓存断点预算、`CalibratedTokenMeter`、`defer_loading`、缓存锚定清理、增量压缩与 `ArtifactSpillStore` |
| **03** | [03-memory-engine-and-storage.md](./03-memory-engine-and-storage.md) | 四层认知记忆金字塔、彻底解耦的双存储后端 SPI（默认 `DocumentVaultMemoryEngine` + 可选 `SqliteHybridStorageBackend`）、双时态图谱消解、`AsyncEmbeddingWorker`、`SleepTimeConsolidator` 与四大 FSM |
| **04** | [04-skill-engine.md](./04-skill-engine.md) | `agentskills.io` `SKILL.md` 标准、6 级多根发现优先级、单真相源 `SkillEngineImpl`、三阶渐进式披露、符号链接安全沙箱与程序性技能演进闭环 |
| **05** | [05-tool-governance-and-sentinel.md](./05-tool-governance-and-sentinel.md) | 全通道唯一 `ToolPort`、4D 工具模型、严格 JSON Schema、读写屏障调度、熔断限流、Sentinel HITL 闭环，以及一等 **Policy Engine**（`PolicyPort` / `DefaultPolicyEngine` / 7 `PolicyPhase` / 单一 `RuntimeFlags` / 扩展 `SecretRedactor` / `PolicyAuditStore` + `GovernanceApi.recentPolicyAudits()`） |
| **06** | [06-mcp-protocol-adapter.md](./06-mcp-protocol-adapter.md) | MCP `2025-11-25` 客户端协议栈、独立 `McpSsePool`、Streamable HTTP 软重连、五大原语全链路桥接、OAuth 2.1 与代际安全 `McpServerSessionFsm` |
| **07** | [07-workflow-and-proactivity-engine.md](./07-workflow-and-proactivity-engine.md) | 统一 `SuperstepWorkflowEngine`（DAG+循环+并行+强类型 Codec+多中断恢复+双路径 Saga 补偿）与双轨主动性引擎（`HeartbeatScheduler` + `CronScheduler`） |
| **08** | [08-realtime-media-and-wakeup.md](./08-realtime-media-and-wakeup.md) | 快慢平面隔离、三层正交实时 FSM（3×4×3×4）、`TURN_BASED_REALTIME` vs `FULL_DUPLEX_LIVE` 双栈能力适配、`turnEpoch` 原子打断、四平面 `SessionSignal`、`MediaPerceptionHub`、环境语义仲裁 SPI 与 `WakeupEngine` |
| **09** | [09-model-provider-and-gateway.md](./09-model-provider-and-gateway.md) | L0 `:lib_ai` 严格 `YoModelCategory.LIVE` vs `REALTIME` 分类、OpenAI `/v1/live/sessions` 官方协议、五大旗舰生态全保真与跨厂商一致性、`ModelRoutingPort` / 5 角色模型槽与 `ModelInvocationFsm` |
| **10** | [10-yobot-personal-agent.md](./10-yobot-personal-agent.md) | 统一单一 PA `YoBotAgentPlugin`（全通道连续性）、分层 `HostPersonaOverride`、四大原生 PA 能力域（记忆工作台/双轨主动关怀/生态扩展/Sentinel 信任与 Activity View） |
| **11** | [11-device-nodes-host-and-acp-boundary.md](./11-device-nodes-host-and-acp-boundary.md) | `lib_device_skill` 正交重构、热插拔多穿戴 Device Node 联邦与仲裁 FSM、`:app` 四层归位、单所有权音频焦点与 FGS 保活、GGEC Bot 7 态视觉与 ACP 预留缝 |
